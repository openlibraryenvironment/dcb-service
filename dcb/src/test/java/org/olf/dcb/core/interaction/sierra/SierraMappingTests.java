package org.olf.dcb.core.interaction.sierra;

import static java.lang.Integer.parseInt;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.notNullValue;
import static org.olf.dcb.core.model.ItemStatusCode.AVAILABLE;
import static org.olf.dcb.core.model.ItemStatusCode.CHECKED_OUT;
import static org.olf.dcb.core.model.ItemStatusCode.UNAVAILABLE;
import static org.olf.dcb.core.model.ItemStatusCode.UNKNOWN;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasCanonicalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasHomeLibraryCode;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalBarcodes;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalIds;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalNames;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isActive;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isBlocked;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotActive;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotBlocked;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotDeleted;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.olf.dcb.core.interaction.Patron;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.ItemStatus;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.ReferenceValueMappingFixture;
import services.k_int.interaction.sierra.FixedField;
import services.k_int.interaction.sierra.items.Location;
import services.k_int.interaction.sierra.items.SierraItem;
import services.k_int.interaction.sierra.patrons.Block;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;

/**
 * How DCB maps what Sierra returns: items, item statuses and patrons. One class, so one application
 * context.
 */
@Slf4j
@DcbTest
class SierraMappingTests {
	@Nested
	class SierraItemMapperTests {
		@Inject
		private SierraItemMapper mapper;
		@Inject
		private SierraLocationLoanPolicy locationLoanPolicy;
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		@Test
		void shouldTolerateNoItemStatus() {

			referenceValueMappingFixture.defineLocalToCanonicalItemTypeRangeMapping(
				"sierra-host-lms", 1, 1, "loanable-item");

			final var item = mapItem(SierraItem.builder()
				.location(Location.builder().code("some-code").build())
				.fixedFields(Map.of(61, FixedField.builder().value("1").build()))
				.build());

			assertThat(item, is(notNullValue()));
		}

		@Nullable
		private Item mapItem(SierraItem item) {
			final var loanPolicies = locationLoanPolicy.forHostLms(DataHostLms.builder()
				.code("sierra-host-lms").clientConfig(Map.of()).build()).block();

			return mapper.mapResultToItem(item, "sierra-host-lms", "134523", Optional.empty(), loanPolicies).block();
		}
	}

	@Nested
	class SierraItemStatusMappingTests {
		private static final String HOST_LMS_CODE = "sierra-host-lms";

		@Inject
		private SierraItemMapper mapper;

		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		@BeforeEach
		public void beforeEach() {
			referenceValueMappingFixture.deleteAll();
		}

		@Test
		void statusIsAvailableWhenCodeIsHyphenAndDueDateIsNotPresent() {
			final var mappedStatus = mapStatus("-", null);

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(AVAILABLE));
		}

		@Test
		void statusIsAvailableWhenCodeIsHyphenAndDueDateIsBlank() {
			final var mappedStatus = mapStatus("-", "");

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(AVAILABLE));
		}

		@Test
		void statusIsCheckedOutWhenCodeIsHyphenAndDueDateIsPresent() {
			final var mappedStatus = mapStatus("-", "2023-04-22T15:55:13Z");

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(CHECKED_OUT));
		}

		/**
		 * These codes come from the
		 * <a href="https://documentation.iii.com/sierrahelp/Content/sril/sril_records_fixed_field_types_item.html#item%20STATUS">
		 * this documentation</a> of standard codes
		 */
		@ParameterizedTest
		@ValueSource(strings = {"m", "!", "$", "n", "z", "o", "t"})
		void statusIsUnavailableWhenCodeAnythingOtherThanHyphen(String code) {
			final var mappedStatus = mapStatus(code, null);

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(UNAVAILABLE));
		}

		@Test
		void statusIsUnknownWhenCodeIsEmpty() {
			final var mappedStatus = mapStatus("", "");

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(UNKNOWN));
		}

		@Test
		void statusIsUnknownWhenSierraStatusIsNull() {
			final var mappedStatus = mapStatus(null, null);

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(UNKNOWN));
		}

		@Nullable
		private ItemStatus mapStatus(String statusCode, String dueDate) {
			return mapper.mapStatus(statusCode, dueDate);
		}
	}

	@Nested
	class SierraPatronMapperTests {
		private final static String HOST_LMS_CODE = "sierra-patron-mapping";
		private final static int MAPPED_LOCAL_PATRON_TYPE = 23;
		private final String MAPPED_CANONICAL_PATRON_TYPE = "UNDERGRAD";

		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		@Inject
		private SierraPatronMapper sierraPatronMapper;

		@BeforeEach
		void beforeEach() {
			referenceValueMappingFixture.deleteAll();

			referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(HOST_LMS_CODE,
				MAPPED_LOCAL_PATRON_TYPE, MAPPED_LOCAL_PATRON_TYPE, "DCB",
				MAPPED_CANONICAL_PATRON_TYPE);
		}

		@Test
		void shouldMapPatron() {
			// Arrange
			final var localPatronId = "583634";
			final var barcode = "5472792742";

			// Act
			final var sierraPatron = SierraPatronRecord.builder()
				.id(parseInt(localPatronId))
				.barcodes(List.of(barcode))
				.names(List.of("first name", "middle name", "last name"))
				.patronType(MAPPED_LOCAL_PATRON_TYPE)
				.homeLibraryCode("home-library")
				.build();

			final var patron = mapToPatron(sierraPatron);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				hasLocalIds(localPatronId),
				hasLocalNames("first name", "middle name", "last name"),
				hasLocalBarcodes(barcode),
				hasLocalPatronType(MAPPED_LOCAL_PATRON_TYPE),
				hasCanonicalPatronType(MAPPED_CANONICAL_PATRON_TYPE),
				hasHomeLibraryCode("home-library"),
				isNotBlocked(),
				isActive(),
				isNotDeleted()
			));
		}

		@Test
		void shouldMapExpiredPatronAsInactive() {
			// Act
			final var sierraPatron = patronWithExpirationDate("2020-01-01");

			final var patron = mapToPatron(sierraPatron);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isNotActive()
			));
		}

		@Test
		void shouldMapUnexpiredPatronAsActive() {
			// Act
			final var sierraPatron = patronWithExpirationDate(
				LocalDate.now().plusYears(1).toString());

			final var patron = mapToPatron(sierraPatron);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isActive()
			));
		}

		@Test
		void shouldMapPatronWithoutExpirationDateAsActive() {
			// Sierra has no explicit active flag, so an absent expiry date must not be
			// interpreted as inactive

			// Act
			final var sierraPatron = patronWithExpirationDate(null);

			final var patron = mapToPatron(sierraPatron);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isActive()
			));
		}

		@Test
		void shouldMapManuallyBlockedPatron() {
			// Act
			final var sierraPatron = SierraPatronRecord.builder()
				.id(parseInt("583634"))
				.barcodes(List.of("5472792742"))
				.names(List.of("first name", "middle name", "last name"))
				.patronType(MAPPED_LOCAL_PATRON_TYPE)
				.homeLibraryCode("home-library")
				.blockInfo(Block.builder()
					.code("blocked")
					.build())
				.build();

			final var patron = mapToPatron(sierraPatron);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isBlocked()
			));
		}

		@Test
		void shouldMapAutomaticallyBlockedPatron() {
			// Act
			final var sierraPatron = patronWithAutomaticBlock("blocked");

			final var patron = mapToPatron(sierraPatron);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isBlocked()
			));
		}

		@Test
		void shouldIgnoreHyphenBlockCode() {
			// Act
			final var sierraPatron = patronWithAutomaticBlock("-");

			final var patron = mapToPatron(sierraPatron);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isNotBlocked()
			));
		}

		@Test
		void shouldIgnoreEmptyBlockCode() {
			// Act
			final var sierraPatron = patronWithAutomaticBlock("");

			final var patron = mapToPatron(sierraPatron);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isNotBlocked()
			));
		}

		@Test
		void shouldIgnoreNullBlockCode() {
			// Act
			final var sierraPatron = patronWithAutomaticBlock(null);

			final var patron = mapToPatron(sierraPatron);

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isNotBlocked()
			));
		}

		private static SierraPatronRecord patronWithExpirationDate(String expirationDate) {
			return SierraPatronRecord.builder()
				.id(5837526)
				.barcodes(List.of("3725562155"))
				.names(List.of("first name", "middle name", "last name"))
				.patronType(MAPPED_LOCAL_PATRON_TYPE)
				.homeLibraryCode("home-library")
				.expirationDate(expirationDate)
				.build();
		}

		private static SierraPatronRecord patronWithAutomaticBlock(String blockCode) {
			return SierraPatronRecord.builder()
				.id(5837526)
				.barcodes(List.of("3725562155"))
				.names(List.of("first name", "middle name", "last name"))
				.patronType(MAPPED_LOCAL_PATRON_TYPE)
				.homeLibraryCode("home-library")
				.autoBlockInfo(Block.builder()
					.code(blockCode)
					.build())
				.build();
		}

		private Patron mapToPatron(SierraPatronRecord sierraPatron) {
			return singleValueFrom(sierraPatronMapper.sierraPatronToHostLmsPatron(
				sierraPatron, HOST_LMS_CODE));
		}
	}
}
