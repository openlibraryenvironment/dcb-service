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

import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;
import services.k_int.interaction.sierra.SierraTestUtils;
import services.k_int.interaction.sierra.patrons.SierraPatronRecord;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * Signing a Sierra patron in by barcode and name, with the name matched as a prefix.
 * Every accepted sign-in is counted by whether the whole surname was typed.
 */
@Property(name = "dcb.patron-auth.name-match", value = "PREFIX")
@MockServerMicronautTest
@TestInstance(PER_CLASS)
class SierraPatronNameSignInTests {
	private static final String HOST_LMS_CODE = "sierra-name-sign-in";
	private static final String BASE_URL = "https://sierra-name-sign-in-tests.com";
	private static final String KEY = "sierra-key";
	private static final String SECRET = "sierra-secret-4471";
	private static final String TOKEN = "sierra-token-5521";
	private static final int LOCAL_PATRON_TYPE = 15;

	static final String NAME_MATCH_METRIC = "dcb.patron.auth.name_match";

	@Inject
	private SierraApiFixtureProvider sierraApiFixtureProvider;
	@Inject
	private HostLmsFixture hostLmsFixture;
	@Inject
	private ReferenceValueMappingFixture referenceValueMappingFixture;
	@Inject
	private MeterRegistry meterRegistry;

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
	void shouldSignInByATwoLetterSurname() {
		patronExists("barcode-2201", "Ng, Wei");
		patronExists("barcode-2202", "Li, Mei");

		assertThat(signIn("barcode-2201", "Ng"), is(notNullValue()));
		assertThat(signIn("barcode-2202", "Li"), is(notNullValue()));
	}

	@Test
	void shouldCountASignInByTheWholeSurnameAsWhole() {
		patronExists("barcode-2203", "Lovelace, Ada");

		final var whole = count("whole");
		final var prefixOnly = count("prefix_only");

		assertThat(signIn("barcode-2203", "lovelace"), is(notNullValue()));

		assertThat(count("whole"), is(whole + 1));
		assertThat(count("prefix_only"), is(prefixOnly));
	}

	@Test
	void shouldCountASignInByPartOfTheSurnameAsPrefixOnly() {
		patronExists("barcode-2204", "Lovelace, Ada");

		final var whole = count("whole");
		final var prefixOnly = count("prefix_only");

		assertThat(signIn("barcode-2204", "Love"), is(notNullValue()));

		assertThat(count("whole"), is(whole));
		assertThat(count("prefix_only"), is(prefixOnly + 1));
	}

	@Test
	void shouldNotCountARefusedName() {
		patronExists("barcode-2205", "Lovelace, Ada");

		final var whole = count("whole");
		final var prefixOnly = count("prefix_only");

		assertThat(signIn("barcode-2205", "Babbage"), is(nullValue()));

		assertThat(count("whole"), is(whole));
		assertThat(count("prefix_only"), is(prefixOnly));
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

	private double count(String result) {
		final var counter = meterRegistry.find(NAME_MATCH_METRIC).tags("result", result).counter();

		return counter == null ? 0 : counter.count();
	}
}
