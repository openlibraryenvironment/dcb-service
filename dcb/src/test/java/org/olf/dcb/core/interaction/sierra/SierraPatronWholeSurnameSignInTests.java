package org.olf.dcb.core.interaction.sierra;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.test.HostLmsFixture;
import org.olf.dcb.test.ReferenceValueMappingFixture;

import jakarta.inject.Inject;
import reactor.core.publisher.Mono;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;
import services.k_int.test.mockserver.MockServerMicronautTest;

/** By default (dcb.patron-auth.name-match unset), a Sierra patron signs in only by their whole surname. */
@MockServerMicronautTest
@TestInstance(PER_CLASS)
class SierraPatronWholeSurnameSignInTests {
	private static final String HOST_LMS_CODE = "sierra-whole-surname";
	private static final String BASE_URL = "https://sierra-whole-surname-tests.com";
	private static final String KEY = "sierra-key";
	private static final String SECRET = "sierra-secret-8812";
	private static final String TOKEN = "sierra-token-3390";
	private static final int LOCAL_PATRON_TYPE = 15;

	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;
	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private ReferenceValueMappingFixture referenceValueMappingFixture;

	private MockServerClient mockServerClient;
	private SierraPatronsAPIFixture sierraPatronsAPIFixture;

	@BeforeAll
	void beforeAll(MockServerClient mockServerClient) {
		this.mockServerClient = mockServerClient;
		sierraPatronsAPIFixture = sierraApiFixtureProvider.patrons(mockServerClient, null);
	}

	@BeforeEach
	void beforeEach() {
		mockServerClient.reset();

		SierraTestUtils.mockFor(mockServerClient, BASE_URL)
			.setValidCredentials(KEY, SECRET, TOKEN, 3600);

		hostLmsFixture.deleteAll();
		hostLmsFixture.createSierraHostLms(HOST_LMS_CODE, KEY, SECRET, BASE_URL, "item");

		referenceValueMappingFixture.deleteAll();
		referenceValueMappingFixture.defineNumericPatronTypeRangeMapping(HOST_LMS_CODE,
			LOCAL_PATRON_TYPE, LOCAL_PATRON_TYPE, "DCB", "dcb-type");
	}

	@Test
	void shouldRefuseAPrefixOfTheSurname() {
		patronExists("barcode-3301", "Lovelace, Ada");

		assertThat(signIn("barcode-3301", "Love"), is(nullValue()));
	}

	@Test
	void shouldSignInByTheWholeSurname() {
		patronExists("barcode-3302", "Lovelace, Ada");

		assertThat(signIn("barcode-3302", "Lovelace"), is(notNullValue()));
		assertThat(signIn("barcode-3302", " lovelace "), is(notNullValue()));
	}

	@Test
	void shouldMatchTheWholeSurnameOnItsLettersAlone() {
		patronExists("barcode-3303", "O'Brien, Pat");

		assertThat(signIn("barcode-3303", "obrien"), is(notNullValue()));
		assertThat(signIn("barcode-3303", "O'Brien"), is(notNullValue()));
		assertThat(signIn("barcode-3303", "OBri"), is(nullValue()));
	}

	private void patronExists(String barcode, String name) {
		sierraPatronsAPIFixture.patronFoundResponse("b", barcode,
			SierraPatronRecord.builder()
				.id(Math.abs(barcode.hashCode()))
				.patronType(LOCAL_PATRON_TYPE)
				.homeLibraryCode("home-library")
				.barcodes(List.of(barcode))
				.names(List.of(name))
				.build());
	}

	private Object signIn(String barcode, String name) {
		return Mono.from(hostLmsFixture.createClient(HOST_LMS_CODE)
				.patronAuth("BASIC/BARCODE+NAME", barcode, name))
			.block();
	}
}
