package org.olf.dcb.core.interaction.ncip;

import java.net.URL;

public final class NcipSchemaPath {
	static final String RESOURCE = "schemas/ncip_v2_02.xsd";

	private NcipSchemaPath() {
	}

	/**
	 * From the classpath, where processResources packages it with the schemas it imports, so it
	 * resolves the same in a directory, a jar or a native image, whatever the working directory.
	 */
	public static URL schemaUrl() {
		final var schema = NcipSchemaPath.class.getClassLoader().getResource(RESOURCE);

		if (schema == null) {
			throw new IllegalStateException("NCIP schema " + RESOURCE + " is not on the classpath");
		}

		return schema;
	}
}
