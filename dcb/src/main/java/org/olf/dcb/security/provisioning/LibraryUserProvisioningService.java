package org.olf.dcb.security.provisioning;

import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.annotation.Transactional;
import java.util.Collection;
import static org.olf.dcb.core.Constants.UUIDs.NAMESPACE_LIBRARY_USER_ACCOUNTS;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.olf.dcb.core.audit.AuditContext;
import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.model.Library;
import org.olf.dcb.core.model.LibraryUserAccount;
import org.olf.dcb.storage.LibraryRepository;
import org.olf.dcb.storage.LibraryUserAccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import services.k_int.utils.UUIDUtils;

/**
 * Creating, listing and disabling DCB Admin for Libraries accounts.
 *
 * <h2>The agency is derived, never supplied</h2>
 *
 * A caller names a library; the agency code comes from that library's record. There is no
 * input field a client could use to scope an account to somebody else's library, which is the
 * same rule as everywhere else here - identity and scope come from data the server resolved,
 * not from the request body.
 *
 * <h2>Provider first, database second</h2>
 *
 * The provider write is the one that cannot be rolled back by a transaction, so it happens
 * first and the local row records what actually exists. The reverse order would leave a
 * binding row pointing at an account that was never created - and a listing would then show
 * somebody an account they do not have.
 *
 * <h2>Scale</h2>
 *
 * Every path here is bounded by one library's staff: tens of rows, one provider call each,
 * issued sequentially. Nothing iterates libraries, and there is no consortium-wide listing to
 * iterate them for.
 */
@Singleton
public class LibraryUserProvisioningService {

	private static final Logger log = LoggerFactory.getLogger(LibraryUserProvisioningService.class);

	private final Optional<IdentityProviderClient> identityProvider;
	private final LibraryUserAccountRepository accountRepository;
	private final LibraryRepository libraryRepository;
	private final AuditedWrites auditedWrites;

	public LibraryUserProvisioningService(Optional<IdentityProviderClient> identityProvider,
		LibraryUserAccountRepository accountRepository, LibraryRepository libraryRepository,
		AuditedWrites auditedWrites) {

		this.identityProvider = identityProvider;
		this.accountRepository = accountRepository;
		this.libraryRepository = libraryRepository;
		this.auditedWrites = auditedWrites;
	}

	/**
	 * Whether this deployment can provision at all.
	 *
	 * <p>A deployment with no provider configured has no client bean, and saying so plainly
	 * is better than a 500 from a null. The UI reads the same fact to decide whether to
	 * render the tab.
	 */
	public boolean isConfigured() {
		return identityProvider.isPresent();
	}

	public Mono<LibraryUserAccount> provision(UUID libraryId, String email, String firstName,
		String lastName, ProvisionableRole role, AuditContext caller, String reason,
		String changeCategory, String changeReferenceUrl) {

		final var provider = require();

		return library(libraryId)
			.flatMap(library -> {
				final var agencyCode = library.getAgencyCode();

				if (agencyCode == null || agencyCode.isBlank()) {
					// An account with no agency claim sees nothing - empty means "no
					// access", not "no restriction". Refusing here is far kinder than
					// creating an account that signs in to an empty application.
					return Mono.error(new HttpStatusException(HttpStatus.CONFLICT,
						"This library has no agency code, so an account for it would have no "
							+ "access to any data. Set the library's agency first."));
				}

				return refuseDuplicate(libraryId, email)
					.then(provider.provision(new IdentityProviderClient.ProvisionRequest(
						email, firstName, lastName, role, agencyCode)))
					.flatMap(provisioned -> record(provisioned, provider, library, role, caller,
						reason, changeCategory, changeReferenceUrl));
			});
	}

	/**
	 * One library's accounts, with the provider's live view of each folded in.
	 *
	 * <p>The stored status is what renders if the provider is unreachable - a staff list
	 * that disappears when the identity provider hiccups is worse than one that is briefly
	 * out of date and says which library it belongs to.
	 */
	public Flux<LibraryUserAccount> list(UUID libraryId) {
		return Flux.from(accountRepository.findByLibraryIdOrderByEmail(libraryId))
			.collectList()
			.flatMapMany(stored -> {
				if (stored.isEmpty() || identityProvider.isEmpty()) {
					return Flux.fromIterable(stored);
				}

				final var ids = stored.stream()
					.map(LibraryUserAccount::getIdentityProviderUserId)
					.toList();

				return identityProvider.get().findByIds(ids)
					.collectMap(IdentityProviderClient.ProvisionedUser::providerUserId)
					.flatMapMany(live -> Flux.fromIterable(stored)
						.map(account -> reconcile(account, live.get(account.getIdentityProviderUserId()))))
					.onErrorResume(error -> {
						log.warn("Could not read live account state for library {}: {}",
							libraryId, error.getMessage());

						return Flux.fromIterable(stored);
					});
			});
	}

	public Mono<LibraryUserAccount> setEnabled(UUID accountId, boolean enabled, AuditContext caller,
		String reason, String changeCategory, String changeReferenceUrl) {

		final var provider = require();

		return account(accountId)
			.flatMap(account -> provider.setEnabled(account.getIdentityProviderUserId(), enabled)
				.then(statusAfter(provider, account, enabled))
				.flatMap(status -> auditedWrites.run(provisioning(caller, reason, changeCategory, changeReferenceUrl),
					() -> Mono.from(accountRepository.update(account
						.setStatus(status)
						.setLastEditedBy(caller.name())
						.setReason(reason)
						.setChangeCategory(changeCategory)
						.setChangeReferenceUrl(changeReferenceUrl))))))
			.map(LibraryUserAccount.class::cast);
	}

	/**
	 * Turns off sign-in at the identity provider for each account, one call at a time, without
	 * changing the stored rows: a deletion job records the status in its own batch. Each call is
	 * idempotent, so a batch that rolls back may repeat it.
	 *
	 * @return how many the provider disabled; none when this deployment has no provider
	 */
	public Mono<Long> disableSignIn(List<UUID> accountIds) {
		if (identityProvider.isEmpty()) {
			return Mono.just(0L);
		}

		final var provider = identityProvider.get();

		return Flux.fromIterable(accountIds)
			.concatMap(accountId -> Mono.from(accountRepository.findById(accountId)))
			.concatMap(account -> provider.setEnabled(account.getIdentityProviderUserId(), false).thenReturn(1L))
			.reduce(0L, Long::sum);
	}

	/**
	 * Disabling is certain; enabling is not. An enabled account is only ACTIVE once the
	 * person has completed the actions email, which the provider knows and this service does
	 * not — so the enable path reads it back instead of writing ACTIVE and being corrected
	 * by the next listing.
	 */
	private static Mono<LibraryUserStatus> statusAfter(IdentityProviderClient provider,
		LibraryUserAccount account, boolean enabled) {

		if (!enabled) {
			return Mono.just(LibraryUserStatus.DISABLED);
		}

		return provider.findByIds(List.of(account.getIdentityProviderUserId()))
			.next()
			.map(IdentityProviderClient.ProvisionedUser::status)
			.onErrorResume(error -> {
				log.warn("Enabled account {} but could not read its state back: {}",
					account.getId(), error.getMessage());

				return Mono.empty();
			})
			// The weaker claim when we cannot tell: an account shown as invited that is
			// really active corrects itself on the next listing, whereas one shown as active
			// that has never had a password sends somebody to chase a working login.
			.defaultIfEmpty(LibraryUserStatus.INVITED);
	}

	public Mono<LibraryUserAccount> resendInvite(UUID accountId) {
		final var provider = require();

		return account(accountId)
			.flatMap(account -> provider.sendInvite(account.getIdentityProviderUserId())
				.thenReturn(account));
	}

	private Mono<LibraryUserAccount> record(IdentityProviderClient.ProvisionedUser provisioned,
		IdentityProviderClient provider, Library library, ProvisionableRole role, AuditContext caller,
		String reason, String changeCategory, String changeReferenceUrl) {

		final var account = LibraryUserAccount.builder()
			// Derived from the provider's id so a retry of the same provision cannot make
			// a second binding for one account. The unique constraint would catch it; a
			// deterministic id means it never gets that far.
			.id(UUIDUtils.nameUUIDFromNamespaceAndString(NAMESPACE_LIBRARY_USER_ACCOUNTS,
				provider.providerName() + ":" + provisioned.providerUserId()))
			.identityProvider(provider.providerName())
			.identityProviderUserId(provisioned.providerUserId())
			.libraryId(library.getId())
			.agencyCode(library.getAgencyCode())
			.email(provisioned.email())
			.firstName(provisioned.firstName())
			.lastName(provisioned.lastName())
			.role(role)
			.status(provisioned.status())
			.lastEditedBy(caller.name())
			.reason(reason)
			.changeCategory(changeCategory)
			.changeReferenceUrl(changeReferenceUrl)
			.build();

		return auditedWrites.run(provisioning(caller, reason, changeCategory, changeReferenceUrl),
				() -> Mono.from(accountRepository.save(account)))
			.map(LibraryUserAccount.class::cast);
	}

	// The caller's identity of record, with the process that acted for them
	private static AuditContext provisioning(AuditContext caller, String reason, String changeCategory,
		String changeReferenceUrl) {

		return new AuditContext(caller.issuer(), caller.subject(), caller.name(), "library user provisioning",
			reason, changeCategory, changeReferenceUrl, null);
	}

	/**
	 * The stored row updated with what the provider actually says, without writing back.
	 *
	 * <p>Not persisted: the provider owns this fact, and a read that writes turns every
	 * listing into a write amplification against the database for no gain.
	 */
	private static LibraryUserAccount reconcile(LibraryUserAccount account,
		IdentityProviderClient.ProvisionedUser live) {

		return live == null ? account : account.setStatus(live.status());
	}

	private Mono<Void> refuseDuplicate(UUID libraryId, String email) {
		return Mono.from(accountRepository.findByLibraryIdAndEmail(libraryId, email))
			.flatMap(_ -> Mono.<Void>error(new HttpStatusException(HttpStatus.CONFLICT,
				"This library already has an account for that email address.")))
			.then();
	}

	private Mono<Library> library(UUID libraryId) {
		return Mono.from(libraryRepository.findById(libraryId))
			.switchIfEmpty(Mono.error(new HttpStatusException(HttpStatus.NOT_FOUND,
				"No library with that id.")))
			.map(Library.class::cast);
	}

	private Mono<LibraryUserAccount> account(UUID accountId) {
		return Mono.from(accountRepository.findById(accountId))
			.switchIfEmpty(Mono.error(new HttpStatusException(HttpStatus.NOT_FOUND,
				"No account with that id.")));
	}

	private IdentityProviderClient require() {
		return identityProvider.orElseThrow(() -> new HttpStatusException(
			HttpStatus.SERVICE_UNAVAILABLE,
			"Account provisioning is not configured on this deployment."));
	}

	/**
	 * Records these of the library's accounts as disabled, in the transaction already open;
	 * {@link #disableSignIn} disables them at the identity provider.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Long> markDisabled(UUID libraryId, Collection<UUID> accountIds) {
		return Mono.from(accountRepository.setStatus(libraryId, accountIds, LibraryUserStatus.DISABLED.name()));
	}

	/** Deletes up to {@code limit} of the library's accounts, in the transaction already open. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Long> deleteLibraryAccounts(UUID libraryId, int limit) {
		return Mono.from(accountRepository.deleteSomeOfLibrary(libraryId, limit));
	}

	/** Whether this deployment manages sign-in at an identity provider. */
	public boolean hasIdentityProvider() {
		return identityProvider.isPresent();
	}

	/**
	 * Turns sign-in back on for these of the library's accounts, at the identity provider and in the
	 * stored rows, in the transaction already open. None without an identity provider.
	 *
	 * @return how many were turned back on
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Long> enableAfterDeletion(UUID libraryId, Collection<UUID> accountIds) {
		if (identityProvider.isEmpty()) {
			return Mono.just(0L);
		}

		final var provider = identityProvider.get();

		return Flux.fromIterable(accountIds)
			.concatMap(accountId -> Mono.from(accountRepository.findById(accountId)))
			.filter(account -> libraryId.equals(account.getLibraryId()))
			.concatMap(account -> provider.setEnabled(account.getIdentityProviderUserId(), true)
				.then(statusAfter(provider, account, true))
				.flatMap(status -> Mono.from(accountRepository.setStatus(libraryId, List.of(account.getId()), status.name()))))
			.reduce(0L, Long::sum);
	}
}
