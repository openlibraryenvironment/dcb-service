package org.olf.dcb.core.interaction.koha;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockserver.client.MockServerClient;
import org.olf.dcb.core.interaction.HostLmsClient;
import org.olf.dcb.core.interaction.Patron;
import org.olf.dcb.core.interaction.koha.dto.KohaPatron;
import org.olf.dcb.test.HostLmsFixture;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;
import services.k_int.test.mockserver.MockServerMicronautTest;

/**
 * With dcb.patron-auth.name-match PREFIX and koha-accepts-first-name true, a Koha patron also signs in
 * by the start of their first name.
 */
@Property(name = "dcb.patron-auth.name-match", value = "PREFIX")
@Property(name = "dcb.patron-auth.koha-accepts-first-name", value = "true")
@MockServerMicronautTest
class KohaFirstNameSignInTests {
	private static final String KOHA_HOST_LMS_CODE = "koha-first-name";
	private static final String KOHA_HOST = "fake-koha-first-name";
	private static final String CARDNUMBER = "CARD-0003";

	@Inject
	private HostLmsFixture hostLmsFixture;

	private MockKohaFixture mockKohaFixture;
	private HostLmsClient client;

	@BeforeEach
	void beforeEach(MockServerClient mockServerClient) {
		mockServerClient.reset();
		hostLmsFixture.deleteAll();

		hostLmsFixture.createKohaHostLms(KOHA_HOST_LMS_CODE, "https://" + KOHA_HOST);
		mockKohaFixture = new MockKohaFixture(mockServerClient, KOHA_HOST);
		client = hostLmsFixture.createClient(KOHA_HOST_LMS_CODE);
	}

	@Test
	void shouldSignInByTheStartOfEitherName() {
		mockKohaFixture.mockPatronsByCardnumber(CARDNUMBER, patron());

		for (var name : List.of("Exa", "Example", "Gr", "Grace")) {
			assertThat(name, signIn(name), is(notNullValue()));
		}

		assertThat(signIn("Babbage"), is(nullValue()));
	}

	private Patron signIn(String name) {
		return client.patronAuth("BASIC/BARCODE+NAME", CARDNUMBER, name).block();
	}

	private static KohaPatron patron() {
		return KohaPatron.builder()
			.patronId(14L)
			.cardnumber(CARDNUMBER)
			.surname("Example")
			.firstname("Grace")
			.libraryId("BRANCH-F")
			.categoryId("AD")
			.expiryDate("2099-12-31")
			.build();
	}
}
