package org.olf.dcb.observability;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;

class ShippedLogLevelsTests {
	@Test
	void flywayReportsEachMigrationAsItRuns() throws Exception {
		final var context = new LoggerContext();
		context.putProperty("DCB_LOG_APPENDERS", "STDOUT");
		final var configurator = new JoranConfigurator();
		configurator.setContext(context);
		// The file, not the resource: the test classpath's own logback.xml shadows it
		configurator.doConfigure(Path.of("src/main/resources/logback.xml").toFile());

		try {
			assertThat(context.getLogger("org.flywaydb").getEffectiveLevel(), is(Level.INFO));
			assertThat(context.getLogger("io.micronaut.flyway").getEffectiveLevel(), is(Level.INFO));
		} finally {
			context.stop();
		}
	}
}
