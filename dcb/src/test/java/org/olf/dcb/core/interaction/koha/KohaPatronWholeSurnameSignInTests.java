package org.olf.dcb.core.interaction.koha;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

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
 * With dcb.patron-auth.name-match set to WHOLE_SURNAME, a Koha patron signs in only by their whole surname,
 * even where Koha is set to accept the start of a first name.
 */
@Property(name = "dcb.patron-auth.name-match", value = "WHOLE_SURNAME")
@Property(name = "dcb.patron-auth.koha-accepts-first-name", value = "true")
@MockServerMicronautTest
class KohaPatronWholeSurnameSignInTests {
	private static final String KOHA_HOST_LMS_CODE = "koha-whole-surname";
	private static final String KOHA_HOST = "fake-koha-whole-surname";
	private static final String CARDNUMBER = "CARD-0002";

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
	void shouldRefuseAPrefixOfTheSurnameOrTheFirstName() {
		mockKohaFixture.mockPatronsByCardnumber(CARDNUMBER, patron("Example", "Grace"));

		assertThat(signIn("Exa"), is(nullValue()));
		assertThat(signIn("Grace"), is(nullValue()));
	}

	@Test
	void shouldSignInByTheWholeSurname() {
		mockKohaFixture.mockPatronsByCardnumber(CARDNUMBER, patron("Example", "Grace"));

		assertThat(signIn("Example"), is(notNullValue()));
		assertThat(signIn(" example "), is(notNullValue()));
	}

	@Test
	void shouldMatchTheWholeSurnameOnItsLettersAlone() {
		mockKohaFixture.mockPatronsByCardnumber(CARDNUMBER, patron("O'Brien", "Pat"));

		assertThat(signIn("obrien"), is(notNullValue()));
		assertThat(signIn("O'Brien"), is(notNullValue()));
		assertThat(signIn("OBri"), is(nullValue()));
	}

	private Patron signIn(String name) {
		return client.patronAuth("BASIC/BARCODE+NAME", CARDNUMBER, name).block();
	}

	private static KohaPatron patron(String surname, String firstname) {
		return KohaPatron.builder()
			.patronId(13L)
			.cardnumber(CARDNUMBER)
			.surname(surname)
			.firstname(firstname)
			.libraryId("BRANCH-W")
			.categoryId("AD")
			.expiryDate("2099-12-31")
			.build();
	}
}
