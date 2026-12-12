package org.olf.dcb.core.deletion;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

import io.micronaut.core.type.Argument;
import io.micronaut.serde.ObjectMapper;

/** Reads a stored checkpoint, and the ids an ANONYMISE entry lists. */
final class DeletionJsonForTests {
	private static final ObjectMapper MAPPER = ObjectMapper.getDefault();

	private DeletionJsonForTests() {
	}

	static DeletionCheckpoint read(String json) {
		try {
			return MAPPER.readValue(json, DeletionCheckpoint.class);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	static List<String> ids(String changes) {
		return field(changes, "ids");
	}

	@SuppressWarnings("unchecked")
	static List<String> field(String changes, String name) {
		try {
			return (List<String>) MAPPER.readValue(changes, Argument.mapOf(String.class, Object.class)).get(name);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
