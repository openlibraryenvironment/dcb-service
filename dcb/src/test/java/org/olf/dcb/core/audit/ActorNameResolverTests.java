package org.olf.dcb.core.audit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.olf.dcb.test.DcbTestContainerContextBuilder;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.Environment;
import io.micronaut.security.authentication.Authentication;

@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class ActorNameResolverTests {
	private static final List<String> DEFAULT_ORDER = List.of("preferred_username", "email", "upn", "name");

	private final AtomicLong nanos = new AtomicLong();
	private final ActorNameResolver resolver = new ActorNameResolver(DEFAULT_ORDER, nanos::get);

	@Test
	void theFirstListedClaimPresentWins() {
		assertThat(nameOf(Map.of("sub", "s", "name", "Jo Smith", "email", "jo@example.org")), is("jo@example.org"));
		assertThat(nameOf(Map.of("sub", "s", "name", "Jo Smith", "preferred_username", "jsmith")), is("jsmith"));
	}

	@Test
	void aBlankOrNonTextClaimIsPassedOver() {
		assertThat(nameOf(Map.of("sub", "s", "preferred_username", " ", "email", List.of("x"), "upn", "jo@example.edu")),
			is("jo@example.edu"));
	}

	@Test
	void withNoListedClaimTheSubjectIsRecorded() {
		assertThat(nameOf(Map.of("iss", "https://idp.example.org", "sub", "subject-1")), is("subject-1"));
	}

	@Test
	void theIdentityIsAlwaysTheIssuerAndSubject() {
		final var context = resolver.contextOf(Authentication.build("micronaut-name",
			Map.of("iss", "https://idp.example.org", "sub", "subject-2", "email", "jo@example.org")), "unused");

		assertThat(context.issuer(), is("https://idp.example.org"));
		assertThat(context.subject(), is("subject-2"));
		assertThat(context.name(), is("jo@example.org"));
		assertThat(context.system(), is(nullValue()));
	}

	@Test
	void withNoAuthenticationTheProcessActs() {
		final var context = resolver.contextOf(null, "locations API");

		assertThat(context.system(), is("locations API"));
		assertThat(context.name(), is(nullValue()));
		assertThat(resolver.nameOf(null), is(nullValue()));
	}

	@Test
	void theWarningComesOnceAnHourPerIssuerAndNamesNoValue() {
		final var warnings = warningsWhile(() -> {
			nameOf(Map.of("iss", "https://one.example.org", "sub", "subject-a", "nickname", "not-listed"));
			nameOf(Map.of("iss", "https://one.example.org", "sub", "subject-b"));
			nameOf(Map.of("iss", "https://two.example.org", "sub", "subject-c"));
			nanos.addAndGet(Duration.ofMinutes(61).toNanos());
			nameOf(Map.of("iss", "https://one.example.org", "sub", "subject-d"));
		});

		assertThat(warnings, hasSize(3));
		assertThat(warnings.get(0), containsString("https://one.example.org"));
		assertThat(warnings.get(0), containsString(DEFAULT_ORDER.toString()));
		assertThat(warnings.get(1), containsString("https://two.example.org"));
		for (var warning : warnings) {
			assertThat(warning, not(containsString("subject-")));
			assertThat(warning, not(containsString("not-listed")));
		}
	}

	@Test
	void anEmptyOrMissingListNamesFromPreferredUsername() {
		final var claims = Map.<String, Object>of("sub", "s", "preferred_username", "jsmith", "email", "jo@example.org");

		assertThat(new ActorNameResolver(List.of()).nameOf(Authentication.build("n", claims)), is("jsmith"));
		assertThat(new ActorNameResolver(null).nameOf(Authentication.build("n", claims)), is("jsmith"));
		assertThat(new ActorNameResolver(null).nameOf(Authentication.build("n", Map.of("sub", "s", "email", "E"))), is("s"));
	}

	@Test
	void aBlankEntryIsIgnored() {
		final var resolver = new ActorNameResolver(Arrays.asList(" ", "email", null));

		assertThat(resolver.nameOf(Authentication.build("n", Map.of("sub", "s", "email", "jo@example.org"))),
			is("jo@example.org"));
	}

	@Test
	void anEmptyListStillStarts() {
		final ApplicationContext context = new DcbTestContainerContextBuilder()
			.environments(Environment.TEST)
			.properties(Map.of(ActorNameResolver.CLAIMS, ""))
			.build();

		try {
			context.start();

			assertThat(context.getBean(ActorNameResolver.class).nameOf(Authentication.build("n",
				Map.of("sub", "s", "email", "E", "preferred_username", "P"))), is("P"));
		}
		finally {
			if (context.isRunning()) {
				context.close();
			}
		}
	}

	@Test
	void theDefaultOrderIsPreferredUsernameEmailUpnName() {
		final ApplicationContext context = new DcbTestContainerContextBuilder()
			.environments(Environment.TEST)
			.build();

		try {
			context.start();
			final var configured = context.getBean(ActorNameResolver.class);

			assertThat(configured.nameOf(Authentication.build("n", Map.of("sub", "s", "name", "N", "upn", "U",
				"email", "E", "preferred_username", "P"))), is("P"));
			assertThat(configured.nameOf(Authentication.build("n", Map.of("sub", "s", "name", "N", "upn", "U",
				"email", "E"))), is("E"));
			assertThat(configured.nameOf(Authentication.build("n", Map.of("sub", "s", "name", "N", "upn", "U"))), is("U"));
			assertThat(configured.nameOf(Authentication.build("n", Map.of("sub", "s", "name", "N"))), is("N"));
		}
		finally {
			if (context.isRunning()) {
				context.close();
			}
		}
	}

	private String nameOf(Map<String, Object> claims) {
		return resolver.nameOf(Authentication.build("micronaut-name", claims));
	}

	private static List<String> warningsWhile(Runnable action) {
		final var logger = (Logger) LoggerFactory.getLogger(ActorNameResolver.class);
		final var captured = new ListAppender<ILoggingEvent>();
		captured.start();
		logger.addAppender(captured);
		try {
			action.run();
		}
		finally {
			logger.detachAppender(captured);
		}
		final var messages = new ArrayList<String>();
		captured.list.stream()
			.filter(event -> event.getLevel() == Level.WARN)
			.forEach(event -> messages.add(event.getFormattedMessage()));
		return messages;
	}
}
