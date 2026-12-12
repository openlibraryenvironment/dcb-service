package org.olf.dcb.graphql;

import org.olf.dcb.core.deletion.DeletionRestoreResult;
import reactor.core.publisher.Mono;
import static org.olf.dcb.security.RoleNames.ADMINISTRATOR;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.olf.dcb.core.api.StaffActionRateLimiter;
import org.olf.dcb.core.deletion.DeletionCategory;
import org.olf.dcb.core.deletion.DeletionJobService;
import org.olf.dcb.core.deletion.DeletionJobView;
import org.olf.dcb.core.deletion.DeletionPlan;
import org.olf.dcb.core.deletion.DeletionRequest;
import org.olf.dcb.core.deletion.DeletionScope;
import org.olf.dcb.core.deletion.DeletionStartResult;
import org.olf.dcb.core.deletion.FinishedRequestHandling;
import org.olf.dcb.security.StaffIdentity;

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;

/**
 * Library and Host LMS deletion. Reading and library-only deletions are ADMIN and
 * CONSORTIUM_ADMIN; every other scope is ADMIN only. Starting, cancelling and
 * restoring act as the verified token's issuer and subject, through the staff action rate limiter.
 */
@Singleton
public class DeletionDataFetchers {
	// Listed by the scopes CONSORTIUM_ADMIN may run, so a new scope is ADMIN only until added here
	private static final Set<DeletionScope> LIBRARY_SCOPES = EnumSet.of(DeletionScope.LIBRARY, DeletionScope.CUSTOM);

	private final DeletionJobService jobs;
	private final StaffActionRateLimiter rateLimiter;

	public DeletionDataFetchers(DeletionJobService jobs, StaffActionRateLimiter rateLimiter) {
		this.jobs = jobs;
		this.rateLimiter = rateLimiter;
	}

	public DataFetcher<CompletableFuture<DeletionPlan>> previewDeletion() {
		return env -> {
			GraphQLRoles.require(env, "previewDeletion", GraphQLRoles.CONSORTIUM);

			final var request = request(env.getArgument("request"));
			requireForScope(env, "previewDeletion", request.scope());

			return jobs.preview(request).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<DeletionStartResult>> startDeletion() {
		return env -> {
			GraphQLRoles.require(env, "startDeletion", GraphQLRoles.CONSORTIUM);

			final var request = request(env.getArgument("request"));
			requireForScope(env, "startDeletion", request.scope());
			final var actor = actor(env);

			return rateLimiter.limit(authentication(env, actor), () -> jobs.start(request, env.getArgument("planToken"),
					env.getArgument("confirmName"), env.getArgument("reason"), env.getArgument("changeCategory"), actor))
				.toFuture();
		};
	}

	public DataFetcher<CompletableFuture<DeletionJobView>> cancelDeletion() {
		return env -> {
			GraphQLRoles.require(env, "cancelDeletion", GraphQLRoles.CONSORTIUM);

			final var id = id(env.getArgument("id"));
			final var actor = actor(env);

			return rateLimiter.limit(authentication(env, actor), () -> jobs.find(id)
					.flatMap(job -> {
						requireForScope(env, "cancelDeletion", job.scope());
						return jobs.cancel(id, actor);
					}))
				.toFuture();
		};
	}

	public DataFetcher<CompletableFuture<DeletionRestoreResult>> restoreLibraryParticipation() {
		return env -> {
			GraphQLRoles.require(env, "restoreLibraryParticipation", GraphQLRoles.CONSORTIUM);

			final var id = id(env.getArgument("id"));
			final var actor = actor(env);

			return rateLimiter.limit(authentication(env, actor), () -> jobs.find(id)
					.switchIfEmpty(Mono.error(() -> new HttpStatusException(HttpStatus.NOT_FOUND, "No deletion job with that id")))
					.flatMap(job -> {
						requireForScope(env, "restoreLibraryParticipation", job.scope());
						return jobs.restoreParticipation(id, actor);
					}))
				.toFuture();
		};
	}

	public DataFetcher<CompletableFuture<DeletionJobView>> deletionJob() {
		return env -> {
			GraphQLRoles.require(env, "deletionJob", GraphQLRoles.CONSORTIUM);

			return jobs.find(id(env.getArgument("id"))).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<List<DeletionJobView>>> deletionJobs() {
		return env -> {
			GraphQLRoles.require(env, "deletionJobs", GraphQLRoles.CONSORTIUM);

			final Integer page = env.getArgument("page");
			final Integer size = env.getArgument("size");

			return jobs.page(page == null ? 0 : page, size == null ? DeletionJobService.MAX_PAGE_SIZE : size)
				.collectList()
				.toFuture();
		};
	}

	private static void requireForScope(DataFetchingEnvironment env, String fetcher, DeletionScope scope) {
		if (!LIBRARY_SCOPES.contains(scope)) {
			GraphQLRoles.require(env, fetcher, Set.of(ADMINISTRATOR));
		}
	}

	private static DeletionJobService.Actor actor(DataFetchingEnvironment env) {
		final var context = env.getGraphQlContext();
		final var identity = text(context.get(GraphQLAudit.ISSUER))
			.flatMap(issuer -> text(context.get(GraphQLAudit.SUBJECT)).map(subject -> new StaffIdentity(issuer, subject)))
			.orElseThrow(() -> new HttpStatusException(HttpStatus.FORBIDDEN,
				"This sign-in names no issuer or subject, so it cannot delete"));

		return new DeletionJobService.Actor(identity, text(context.get("userName")).orElse(null));
	}

	// The limiter keys on the token's issuer and subject, which the GraphQL context carries
	private static Authentication authentication(DataFetchingEnvironment env, DeletionJobService.Actor actor) {
		final Collection<String> roles = env.getGraphQlContext().get("roles");

		return Authentication.build(actor.identity().subject(), roles == null ? List.of() : roles,
			Map.of("iss", actor.identity().issuer(), "sub", actor.identity().subject()));
	}

	@SuppressWarnings("unchecked")
	private static DeletionRequest request(Object argument) {
		if (!(argument instanceof Map<?, ?> fields)) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "A deletion request is required");
		}

		final var categories = Optional.ofNullable((Collection<Object>) fields.get("categories"))
			.map(values -> values.stream().map(value -> DeletionCategory.valueOf(value.toString())).toList())
			.map(values -> values.isEmpty() ? EnumSet.noneOf(DeletionCategory.class) : EnumSet.copyOf(values))
			.orElse(null);

		return new DeletionRequest(
			DeletionScope.valueOf(fields.get("scope").toString()),
			optionalId(fields.get("libraryId")),
			optionalId(fields.get("hostLmsId")),
			categories,
			Optional.ofNullable(fields.get("finishedRequests")).map(Object::toString).map(FinishedRequestHandling::valueOf)
				.orElse(null),
			(Boolean) fields.get("disableSignIn"),
			(Boolean) fields.get("keepLibraryProfiles"));
	}

	private static UUID optionalId(Object value) {
		return value == null ? null : id(value);
	}

	private static UUID id(Object value) {
		try {
			return UUID.fromString(String.valueOf(value));
		}
		catch (IllegalArgumentException e) {
			throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Not an id");
		}
	}

	private static Optional<String> text(Object value) {
		return value instanceof String text && !text.isBlank() ? Optional.of(text) : Optional.empty();
	}
}
