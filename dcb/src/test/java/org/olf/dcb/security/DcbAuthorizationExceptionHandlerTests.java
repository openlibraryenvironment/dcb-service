package org.olf.dcb.security;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import org.junit.jupiter.api.Test;
import org.olf.dcb.test.DcbTest;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import jakarta.inject.Inject;

@DcbTest
class DcbAuthorizationExceptionHandlerTests {
	private static final String BARCODE = "SECRET-27182";
	private static final String TOKEN = "not-a-known-token-31415";
	private static final String PATH = "/patrons/requests/some-host-lms";

	@Inject
	@Client("/")
	private HttpClient client;

	@Test
	void aRefusedRequestIsReportedWithoutItsQueryStringOrCredential() {
		final var logger = (Logger) LoggerFactory.getLogger(DcbAuthorizationExceptionHandler.class);
		final var captured = new ListAppender<ILoggingEvent>();
		final var previousLevel = logger.getLevel();
		final var previousOut = System.out;
		final var out = new ByteArrayOutputStream();

		captured.start();
		logger.addAppender(captured);
		logger.setLevel(Level.TRACE);
		System.setOut(new PrintStream(out, true, UTF_8));

		final HttpClientResponseException refused;

		try {
			refused = assertThrows(HttpClientResponseException.class,
				() -> client.toBlocking().retrieve(
					HttpRequest.GET(PATH + "?barcode=" + BARCODE).bearerAuth(TOKEN)));
		}
		finally {
			System.setOut(previousOut);
			logger.detachAppender(captured);
			logger.setLevel(previousLevel);
		}

		assertThat(refused.getStatus(), is(HttpStatus.UNAUTHORIZED));

		final var printed = out.toString(UTF_8);
		assertThat(printed, not(containsString(BARCODE)));
		assertThat(printed, not(containsString(TOKEN)));

		final var logged = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
		assertThat(String.join("\n", logged), not(containsString(BARCODE)));
		assertThat(String.join("\n", logged), not(containsString(TOKEN)));
		assertThat(logged, hasItem(containsString("GET " + PATH)));
	}
}
