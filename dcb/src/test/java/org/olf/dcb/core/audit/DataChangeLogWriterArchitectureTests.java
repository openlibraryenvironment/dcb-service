package org.olf.dcb.core.audit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Every class that writes a table audit_trigger() watches goes through AuditedWrites, so the
 * log names who acted rather than whoever last edited the row.
 * <p>
 * Reads source, as GraphQLSecurityArchitectureTests does: the question is whether a write is
 * wrapped, and that is a call inside a lambda that no reflection can see. A class that declares
 * a repository of an audited table and calls a write method on it must also use AuditedWrites.
 */
class DataChangeLogWriterArchitectureTests {
	private static final Set<String> AUDITED_REPOSITORIES = Set.of("AgencyRepository",
		"AnnouncementRepository", "ConsortiumContactRepository", "ConsortiumFunctionalSettingRepository",
		"ConsortiumRepository", "FunctionalSettingRepository", "HostLmsRepository", "LibraryContactRepository",
		"LibraryGroupMemberRepository", "LibraryGroupRepository", "LibraryRepository",
		"LibraryUserAccountRepository", "LocationRepository", "NumericRangeMappingRepository",
		"PersonRepository", "ReferenceValueMappingRepository", "RoleRepository");

	/** Writes that touch only columns the trigger ignores, so there is no one to name. */
	private static final Map<String, String> EXEMPT = Map.of(
		"org/olf/dcb/core/svc/HostLmsPingService.java", "updateLastPing writes only last_ping");

	private static final Pattern DECLARATION = Pattern.compile("\\b([A-Z][A-Za-z]*Repository)\\s+([a-z][A-Za-z0-9_]*)\\b");
	private static final String WRITE = "\\s*\\.\\s*(save|update|delete|persist|insert|upsert|markAs|remove)[A-Za-z]*\\s*\\(";

	private static final Path MAIN = Path.of("src/main/java");

	@Test
	void everyWriterOfAnAuditedTableUsesAuditedWrites() {
		final var writers = writers();

		assertThat("the scan found the writers at all", writers, hasItem("org/olf/dcb/graphql/UpdateLocationDataFetcher.java"));

		final var unwrapped = writers.stream()
			.filter(file -> !EXEMPT.containsKey(file))
			.filter(file -> !read(MAIN.resolve(file)).contains("AuditedWrites"))
			.toList();

		assertThat("classes writing an audited table without AuditedWrites", unwrapped, is(empty()));
	}

	private static List<String> writers() {
		try (Stream<Path> files = Files.walk(MAIN)) {
			return files.filter(path -> path.toString().endsWith(".java"))
				.filter(path -> !path.toString().replace('\\', '/').contains("/storage/"))
				.filter(DataChangeLogWriterArchitectureTests::writesAnAuditedTable)
				.map(path -> MAIN.relativize(path).toString().replace('\\', '/'))
				.sorted()
				.toList();
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static boolean writesAnAuditedTable(Path file) {
		final var source = read(file);
		final var declarations = DECLARATION.matcher(source);

		while (declarations.find()) {
			if (AUDITED_REPOSITORIES.contains(declarations.group(1))
				&& Pattern.compile("\\b" + Pattern.quote(declarations.group(2)) + WRITE).matcher(source).find()) {
				return true;
			}
		}

		return false;
	}

	private static String read(Path file) {
		try {
			return Files.readString(file);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
