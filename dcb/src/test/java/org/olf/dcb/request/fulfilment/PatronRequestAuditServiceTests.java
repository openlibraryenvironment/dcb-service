package org.olf.dcb.request.fulfilment;

import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.notNullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.core.model.PatronRequest.Status.LOANED;
import static org.olf.dcb.core.model.PatronRequest.Status.RESOLVED;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasAuditDataProperty;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasBriefDescription;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasFromStatus;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasNestedAuditDataProperty;
import static org.olf.dcb.test.matchers.PatronRequestAuditMatchers.hasToStatus;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.PatronRequestsFixture;

import jakarta.inject.Inject;

@DcbTest
class PatronRequestAuditServiceTests {
	@Inject
	private PatronRequestsFixture patronRequestsFixture;

	@Inject
	private PatronRequestAuditService patronRequestAuditService;

	@BeforeEach
	void beforeEach() {
		patronRequestsFixture.deleteAll();
	}

	@Test
	void shouldSaveAuditRecordForARequestMovedIntoError() {
		// Arrange
		final var patronRequest = PatronRequest.builder()
			.id(UUID.randomUUID())
			.status(ERROR)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		// Act
		singleValueFrom(patronRequestAuditService.addAuditEntry(
			patronRequest, RESOLVED, ERROR, Optional.of("Some message"),
			Optional.of(Map.of(
				"someProperty", "some value",
				"someNestedProperty", Map.of("otherProperty", "other value")
			))
		));

		// Assert
		final var onlyAuditEntry = patronRequestsFixture.findOnlyAuditEntry(patronRequest);

		assertThat(onlyAuditEntry, allOf(
			notNullValue(),
			hasBriefDescription("Some message"),
			hasFromStatus(RESOLVED),
			hasToStatus(ERROR),
			hasAuditDataProperty("someProperty", "some value"),
			hasNestedAuditDataProperty("someNestedProperty", "otherProperty", "other value")
		));
	}

	@Test
	void shouldNotRecordAChangeIntoErrorForARequestThatIsNotInError() {
		final var patronRequest = PatronRequest.builder()
			.id(UUID.randomUUID())
			.status(LOANED)
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		final var written = singleValueFrom(patronRequestAuditService.addAuditEntry(
			patronRequest, LOANED, ERROR, Optional.of("No barcode for the patron"),
			Optional.of(Map.of("someProperty", "some value"))));

		assertThat(written, notNullValue());
		assertThat(patronRequestsFixture.findOnlyAuditEntry(patronRequest), allOf(
			hasBriefDescription("No barcode for the patron"),
			hasFromStatus(LOANED),
			hasToStatus(LOANED),
			hasAuditDataProperty("someProperty", "some value")
		));
	}

	@Test
	void shouldKeepTheWholeOfAMessageTooLongForTheBriefDescription() {
		final var patronRequest = PatronRequest.builder()
			.id(UUID.randomUUID())
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		final var message = "Alma refused a hold. ".repeat(15) + "The end of the message names the cause.";

		singleValueFrom(patronRequestAuditService.addAuditEntry(patronRequest, message, Map.of()));

		final var onlyAuditEntry = patronRequestsFixture.findOnlyAuditEntry(patronRequest);

		assertThat(onlyAuditEntry.getBriefDescription().length() <= 254, is(true));
		assertThat(onlyAuditEntry, hasAuditDataProperty("fullMessage", message));
	}

	@Test
	void shouldNotRepeatAMessageThatFitsTheBriefDescription() {
		final var patronRequest = PatronRequest.builder()
			.id(UUID.randomUUID())
			.build();

		patronRequestsFixture.savePatronRequest(patronRequest);

		singleValueFrom(patronRequestAuditService.addAuditEntry(patronRequest, "Short", Map.of()));

		assertThat(patronRequestsFixture.findOnlyAuditEntry(patronRequest).getAuditData().containsKey("fullMessage"),
			is(false));
	}
}
