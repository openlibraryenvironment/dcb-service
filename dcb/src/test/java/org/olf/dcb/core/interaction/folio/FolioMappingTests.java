package org.olf.dcb.core.interaction.folio;

import static java.util.UUID.randomUUID;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.olf.dcb.core.interaction.shared.NumericItemTypeMapper.UNKNOWN_NO_MAPPING_FOUND;
import static org.olf.dcb.core.interaction.shared.NumericItemTypeMapper.UNKNOWN_NULL_LOCAL_ITEM_TYPE;
import static org.olf.dcb.core.model.ItemStatusCode.AVAILABLE;
import static org.olf.dcb.core.model.ItemStatusCode.CHECKED_OUT;
import static org.olf.dcb.core.model.ItemStatusCode.UNAVAILABLE;
import static org.olf.dcb.core.model.ItemStatusCode.UNKNOWN;
import static org.olf.dcb.test.PublisherUtils.singleValueFrom;
import static org.olf.dcb.test.matchers.ItemMatchers.hasCanonicalItemType;
import static org.olf.dcb.test.matchers.ThrowableMatchers.hasMessage;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalBarcodes;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalIds;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalNames;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasLocalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasNoCanonicalPatronType;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.hasNoHomeLibraryCode;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isActive;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isBlocked;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotActive;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotBlocked;
import static org.olf.dcb.test.matchers.interaction.PatronMatchers.isNotDeleted;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.olf.dcb.core.interaction.Patron;
import org.olf.dcb.core.interaction.shared.NoPatronTypeMappingFoundException;
import org.olf.dcb.core.model.DataHostLms;
import org.olf.dcb.core.model.Item;
import org.olf.dcb.core.model.ItemStatus;
import org.olf.dcb.test.DcbTest;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;

/**
 * How DCB maps what FOLIO returns: items, material types, patron types and users. One class, so one
 * application context.
 */
@DcbTest
class FolioMappingTests {
	@Nested
	class ConsortialFolioHostLmsClientPatronTypeTests {
		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;
		@Inject
		private HostLmsFixture hostLmsFixture;

		@BeforeEach
		public void beforeEach() {
			referenceValueMappingFixture.deleteAll();
			hostLmsFixture.deleteAll();
		}

		@Test
		void shouldDetermineCanonicalPatronTypeBasedUponLocalPatronType() {
			// Arrange
			final var hostLms = createFolioHostLms();

			referenceValueMappingFixture.definePatronTypeMapping(hostLms.getCode(),
				"local-patron-type", "DCB", "canonical-patron-type");

			// Act
			final var client = hostLmsFixture.createClient(hostLms.getCode());

			final var canonicalPatronType = singleValueFrom(
				client.findCanonicalPatronType("local-patron-type", null));

			// Assert
			assertThat(canonicalPatronType, is("canonical-patron-type"));
		}

		@Test
		void shouldDetermineLocalPatronTypeBasedUponDirectMapping() {
			// Arrange
			final var hostLms = createFolioHostLms();

			referenceValueMappingFixture.definePatronTypeMapping( "DCB", "canonical-patron-type", hostLms.getCode(), "local-patron-type");
			// referenceValueMappingFixture.definePatronTypeMapping(hostLms.getCode(), "local-patron-type", "DCB", "canonical-patron-type");

			// Act
			final var client = hostLmsFixture.createClient(hostLms.getCode());

			final var localPatronType = singleValueFrom(
				client.findLocalPatronType("canonical-patron-type"));

			// Assert
			assertThat(localPatronType, is("local-patron-type"));
		}

		@Test
		void shouldFailToDetermineCanonicalPatronTypeWhenNoMappingIsDefined() {
			// Arrange
			final var hostLms = createFolioHostLms();

			// Act
			final var client = hostLmsFixture.createClient(hostLms.getCode());

			final var exception = assertThrows(NoPatronTypeMappingFoundException.class,
				() -> singleValueFrom(client.findCanonicalPatronType("local-patron-type", null)));

			// Assert
			assertThat(exception, hasMessage(
				"Unable to map patron type \"local-patron-type\" on Host LMS: \"folio-host-lms\" to canonical value"));
		}

		@Test
		void shouldFailToDetermineLocalPatronTypeWhenNoMappingIsDefined() {
			// Arrange
			final var hostLms = createFolioHostLms();

			// Act
			final var client = hostLmsFixture.createClient(hostLms.getCode());

			final var exception = assertThrows(NoPatronTypeMappingFoundException.class,
				() -> singleValueFrom(client.findLocalPatronType("canonical-patron-type")));

			// Assert
			assertThat(exception, hasMessage(
				"Unable to map canonical patron type \"canonical-patron-type\" to a patron type on Host LMS: \"folio-host-lms\""));
		}

		@Test
		void shouldFailToDetermineLocalPatronWithoutMapping() {
			// This is counter-intuitive
			// At the moment, this only checks for a mapping from local to canonical
			// and uses the source value (rather than the target value)
			//
			// Meaning it will fail even if a canonical to local mapping is defined
			//
			// This is intended to deter folks from defining duplicate mappings in both directions

			// Arrange
			final var hostLms = createFolioHostLms();

			// Deliberately don't provider the mapping
			// referenceValueMappingFixture.definePatronTypeMapping( "DCB", "canonical-patron-type", hostLms.getCode(), "local-patron-type");

			// Act
			final var client = hostLmsFixture.createClient(hostLms.getCode());

			final var exception = assertThrows(NoPatronTypeMappingFoundException.class, () -> singleValueFrom(client.findLocalPatronType("canonical-patron-type")));

			// Assert
			assertThat(exception, hasMessage( "Unable to map canonical patron type \"canonical-patron-type\" to a patron type on Host LMS: \"folio-host-lms\""));
		}

		private DataHostLms createFolioHostLms() {
			return hostLmsFixture.createFolioHostLms("folio-host-lms",
				"http://some-folio-system", "", "", "");
		}
	}

	@Nested
	class ConsortialFolioItemMapperTests {
		/**
		 * The codes used here come from
		 * <a href="https://github.com/folio-org/mod-inventory-storage/blob/294f8c42b48d9099b49f37fc7c193bb5e36bf918/ramls/item.json#L253>this documentation</a>
		 */

		private static final String HOST_LMS_CODE = "folio-host-lms";

		@Inject
		private ConsortialFolioItemMapper mapper;

		@Test
		void statusIsAvailableWhenCodeIsAvailable() {
			final var mappedStatus = mapFolioStatus("Available");

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(AVAILABLE));
		}

		@Test
		void statusIsCheckedOutWhenCodeIsCheckedOut() {
			final var mappedStatus = mapFolioStatus("Checked out");

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(CHECKED_OUT));
		}

		@ParameterizedTest
		@ValueSource(strings = {
			"Aged to lost",
			"Claimed returned",
			"Declared lost",
			"In process",
			"In process (non-requestable)",
			"Intellectual item",
			"Long missing",
			"Lost and paid",
			"Missing",
			"On order",
			"Restricted",
			"Order closed",
			"Unavailable",
			"Unknown",
			"Withdrawn"
		})
		void statusIsUnavailableWhenCodeAnythingElse(String statusCode) {
			final var mappedStatus = mapFolioStatus(statusCode);

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(UNAVAILABLE));
		}

		@Test
		void statusIsUnknownWhenCodeIsNull() {
			final var mappedStatus = mapFolioStatus(null);

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(UNKNOWN));
		}

		@Test
		void statusIsUnknownWhenCodeIsEmpty() {
			final var mappedStatus = mapFolioStatus("");

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(UNKNOWN));
		}

		@Test
		void statusIsUnknownWhenCodeIsEmptyString() {
			final var mappedStatus = mapFolioStatus("");

			assertThat(mappedStatus, is(notNullValue()));
			assertThat(mappedStatus.getCode(), is(UNKNOWN));
		}

		@Nullable
		private ItemStatus mapFolioStatus(String statusCode) {
			return mapper.mapStatus(statusCode, HOST_LMS_CODE)
				.block();
		}
	}

	@Nested
	class MaterialTypeToItemTypeMappingServiceTests {
		@Inject
		private MaterialTypeToItemTypeMappingService materialTypeToItemTypeMappingService;

		@Inject
		private ReferenceValueMappingFixture referenceValueMappingFixture;

		@BeforeEach
		void beforeEach() {
			referenceValueMappingFixture.deleteAll();
		}

		@Test
		void shouldEnrichItemWithItemTypeMappedFromMaterialTypeName() {
			// Arrange
			referenceValueMappingFixture.defineLocalToCanonicalItemTypeMapping("folio-host-lms",
				"book", "canonical-book");

			// Act
			final var item = exampleItem("book");

			final var enrichedItem = enrichItemWithItemType(item);

			// Assert
			assertThat(enrichedItem, hasCanonicalItemType("canonical-book"));
		}

		@Test
		void shouldMapNullLocalItemTypeCodeToUnknown() {
			// Act
			final var item = exampleItem(null);

			final var enrichedItem = enrichItemWithItemType(item);

			// Assert
			assertThat(enrichedItem, hasCanonicalItemType(UNKNOWN_NULL_LOCAL_ITEM_TYPE));
		}

		@Test
		void shouldTolerateUnmappedLocalItemTypeCodeToUnknown() {
			// Act
			final var item = exampleItem("unmapped-type");

			final var enrichedItem = enrichItemWithItemType(item);

			// Assert
			assertThat(enrichedItem, hasCanonicalItemType(UNKNOWN_NO_MAPPING_FOUND));
		}

		@Test
		void shouldNotUseMappingForDifferentHostLms() {
			// Arrange
			referenceValueMappingFixture.defineLocalToCanonicalItemTypeMapping("another-folio-host-lms",
				"book", "canonical-book");

			// Act
			final var item = exampleItem("unmapped-type");

			final var enrichedItem = enrichItemWithItemType(item);

			// Assert
			assertThat(enrichedItem, hasCanonicalItemType(UNKNOWN_NO_MAPPING_FOUND));
		}

		private static Item exampleItem(String materialTypeName) {
			return Item.builder()
				.localItemTypeCode(materialTypeName)
				.owningContext("folio-host-lms")
				.build();
		}

		private Item enrichItemWithItemType(Item item) {
			return materialTypeToItemTypeMappingService.enrichItemWithMappedItemType(item)
				.block();
		}
	}

	@Nested
	class UserToPatronConverterTests {
		@Inject
		private ConversionService conversionService;

		@Test
		void shouldMapUserToPatron() {
			// Arrange
			final var barcode = "67375297";
			final var localId = randomUUID().toString();
			final var patronGroupName = "undergraduate";

			final var user = User.builder()
				.id(localId)
				.patronGroupName(patronGroupName)
				.barcode(barcode)
				.personal(User.PersonalDetails.builder()
					.firstName("first name")
					.middleName("middle name")
					.lastName("last name")
					.preferredFirstName("preferred first name")
					.build())
				.blocked(false)
				.active(true)
				.build();

			// Act
			final var patron = conversionService.convert(user, Patron.class).orElseThrow();

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				hasLocalIds(localId),
				hasLocalPatronType(patronGroupName),
				hasNoCanonicalPatronType(),
				hasLocalBarcodes(barcode),
				hasNoHomeLibraryCode(),
				hasLocalNames("first name", "middle name", "last name"),
				isActive(),
				isNotBlocked(),
				isNotDeleted()
			));
		}

		@Test
		void shouldMapBlockedUserToPatron() {
			// Arrange
			final var barcode = "67375297";
			final var localId = randomUUID().toString();
			final var patronGroupName = "undergraduate";

			final var user = User.builder()
				.id(localId)
				.patronGroupName(patronGroupName)
				.barcode(barcode)
				.personal(User.PersonalDetails.builder()
					.firstName("first name")
					.middleName("middle name")
					.lastName("last name")
					.preferredFirstName("preferred first name")
					.build())
				.blocked(true)
				.build();

			// Act
			final var patron = conversionService.convert(user, Patron.class).orElseThrow();

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isBlocked()
			));
		}

		@Test
		void shouldMapInactiveUserToPatron() {
			// Arrange
			final var barcode = "17452745";
			final var localId = randomUUID().toString();
			final var patronGroupName = "undergraduate";

			final var user = User.builder()
				.id(localId)
				.patronGroupName(patronGroupName)
				.barcode(barcode)
				.personal(User.PersonalDetails.builder()
					.firstName("first name")
					.middleName("middle name")
					.lastName("last name")
					.preferredFirstName("preferred first name")
					.build())
				.active(false)
				.build();

			// Act
			final var patron = conversionService.convert(user, Patron.class).orElseThrow();

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isNotActive(),
				isNotBlocked(),
				isNotDeleted()
			));
		}

		@Test
		void shouldDefaultToNotBlockedWhenNoBlockedFieldProvided() {
			// Arrange
			final var barcode = "67375297";
			final var localId = randomUUID().toString();
			final var patronGroupName = "undergraduate";

			final var user = User.builder()
				.id(localId)
				.patronGroupName(patronGroupName)
				.barcode(barcode)
				.personal(User.PersonalDetails.builder()
					.firstName("first name")
					.middleName("middle name")
					.lastName("last name")
					.preferredFirstName("preferred first name")
					.build())
				.build();

			// Act
			final var patron = conversionService.convert(user, Patron.class).orElseThrow();

			// Assert
			assertThat(patron, allOf(
				notNullValue(),
				isNotBlocked()
			));
		}
	}
}
