package org.olf.dcb.core.deletion;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The batch limit: absent or unreadable means 2, and anything outside 1 to 16 or above half the pool is brought within it. */
class DeletionConfigTests {
	@ParameterizedTest(name = "setting {0} with a pool of {1} allows {2}")
	@CsvSource(nullValues = "absent", value = {
		"absent, 40, 2",
		"'',     40, 2",
		"two,    40, 2",
		"17,     40, 16",
		"0,      40, 1",
		"3,      4,  2",
		"absent, 3,  1",
		"2,      1,  1",
		"4,      many, 4"})
	void theBatchLimitIsBroughtWithinItsBounds(String setting, String poolMaxSize, int allowed) {
		assertThat(DeletionConfig.validated(setting, poolMaxSize), is(allowed));
	}
}
