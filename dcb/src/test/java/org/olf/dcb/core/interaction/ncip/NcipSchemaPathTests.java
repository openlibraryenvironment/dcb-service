package org.olf.dcb.core.interaction.ncip;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;

class NcipSchemaPathTests {
	private static final List<String> SCHEMAS = List.of(
		"ncip_v2_02.xsd", "openrs-ncip-fallback-host.xsd", "openrs_ncip_extension.xsd");

	@Test
	void resolvesTheSchemaFromTheClasspathRatherThanTheWorkingDirectory() {
		assertThat(NcipSchemaPath.schemaUrl(),
			is(getClass().getClassLoader().getResource(NcipSchemaPath.RESOURCE)));
	}

	@Test
	void loadsTheSchemaAndItsImportsFromAnArchive() throws Exception {
		// Not a @TempDir: the JDK's jar URL cache keeps the archive open, and Windows then
		// refuses the directory's deletion
		final var archive = Files.createTempFile("ncip-schemas", ".jar");
		archive.toFile().deleteOnExit();
		writeSchemasInto(archive);

		final var schema = URI.create(
			"jar:" + archive.toUri() + "!/" + NcipSchemaPath.RESOURCE).toURL();

		assertDoesNotThrow(() -> new NcipSchemaValidator(schema));
	}

	private void writeSchemasInto(Path archive) throws IOException {
		try (var jar = new JarOutputStream(Files.newOutputStream(archive))) {
			for (String name : SCHEMAS) {
				try (var schema = getClass().getClassLoader().getResourceAsStream("schemas/" + name)) {
					jar.putNextEntry(new JarEntry("schemas/" + name));
					schema.transferTo(jar);
					jar.closeEntry();
				}
			}
		}
	}
}
