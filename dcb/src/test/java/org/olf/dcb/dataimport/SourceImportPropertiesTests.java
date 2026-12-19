package org.olf.dcb.dataimport;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;


/** The vanished-record limit: a tenth unless set, and a share between none and all of a catalogue. */
class SourceImportPropertiesTests {
	@Test
	void shouldDefaultToProcessingUnchangedRecords() {
		assertThat(new SourceImportProperties().isSkipUnchangedRecords(), is(false));
	}

	@Test
	void shouldDefaultTheVanishedLimitToATenth() {
		assertThat(new SourceImportProperties().getVanishedMaxShare(), is(0.10));
	}

	@Test
	void shouldRejectAVanishedLimitAboveOne() {
		final var error = assertThrows(IllegalArgumentException.class,
			() -> new SourceImportProperties().setVanishedMaxShare(10));

		assertThat(error.getMessage(), containsString("dcb.source-import.vanished-max-share"));
	}

	@Test
	void shouldRejectANegativeVanishedLimit() {
		assertThrows(IllegalArgumentException.class,
			() -> new SourceImportProperties().setVanishedMaxShare(-0.1));
	}
}
