package org.olf.dcb.architecture;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.lang.model.element.Modifier;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;

/**
 * A Sierra model whose toString Lombok generates leaves out every field named as a PIN, password,
 * secret or token, so the value never reaches a log line or a problem built from the object.
 * <p>
 * The rule reads the source with the JDK's own parser: {@code @ToString.Exclude} is discarded at
 * compile time, and the ArchUnit release on the test classpath cannot read Java 25 class files.
 */
class SierraCredentialToStringArchitectureTests {
	private static final List<String> SIERRA_PACKAGES = List.of(
		"org/olf/dcb/core/interaction/sierra",
		"services/k_int/interaction/sierra");

	// The last word of the name: patronPin and clientSecret count, mapping and tokenLifetime do not
	private static final Pattern CREDENTIAL_NAME = Pattern.compile(
		"(?i:pin|password|secret|token)|.*[a-z0-9](?:Pin|PIN|Password|Secret|Token)|.*_(?i:pin|password|secret|token)");

	private static final Set<String> TO_STRING_GENERATORS = Set.of("Data", "Value", "ToString");

	@Test
	void sierraCredentialFieldsAreLeftOutOfTheGeneratedToString() throws IOException {
		final var scan = scan(SIERRA_PACKAGES.stream().map(sourceRoot()::resolve).toList());

		assertFalse(scan.credentialFields().isEmpty(),
			"Found no credential fields in Lombok classes to check: the scan is not reading the Sierra sources");

		assertTrue(scan.printed().isEmpty(),
			() -> "Fields named as a PIN, password, secret or token need @ToString.Exclude: " + scan.printed());
	}

	record Scan(List<String> credentialFields, List<String> printed) { }

	static Scan scan(List<Path> roots) throws IOException {
		final var files = new ArrayList<Path>();

		for (final var root : roots) {
			files.addAll(sourceFilesUnder(root));
		}

		final var credentialFields = new ArrayList<String>();
		final var printed = new ArrayList<String>();
		final var compiler = ToolProvider.getSystemJavaCompiler();

		try (var fileManager = compiler.getStandardFileManager(null, null, UTF_8)) {
			final var task = (JavacTask) compiler.getTask(null, fileManager, diagnostic -> { },
				List.of("-proc:none"), null, fileManager.getJavaFileObjectsFromPaths(files));

			for (final CompilationUnitTree unit : task.parse()) {
				new TreeScanner<Void, Void>() {
					@Override
					public Void visitClass(ClassTree type, Void unused) {
						final var generator = toStringGenerator(unit, type);

						if (generator != null) {
							for (final var member : type.getMembers()) {
								if (member instanceof VariableTree field && isCredential(field)) {
									final var name = unit.getPackageName() + "." + type.getSimpleName() + "." + field.getName();

									credentialFields.add(name);

									if (isPrinted(unit, generator, field)) {
										printed.add(name);
									}
								}
							}
						}

						return super.visitClass(type, unused);
					}
				}.scan(unit, null);
			}
		}

		return new Scan(credentialFields, printed);
	}

	private static AnnotationTree toStringGenerator(CompilationUnitTree unit, ClassTree type) {
		return type.getModifiers().getAnnotations().stream()
			.filter(annotation -> TO_STRING_GENERATORS.stream()
				.anyMatch(generator -> isLombok(unit, annotation, generator)))
			.findFirst()
			.orElse(null);
	}

	private static boolean isCredential(VariableTree field) {
		return !field.getModifiers().getFlags().contains(Modifier.STATIC)
			&& CREDENTIAL_NAME.matcher(field.getName()).matches();
	}

	private static boolean isPrinted(CompilationUnitTree unit, AnnotationTree generator, VariableTree field) {
		final var annotations = field.getModifiers().getAnnotations();
		final var options = generator.getArguments().toString();

		if (options.contains("onlyExplicitlyIncluded = true")) {
			return annotations.stream().anyMatch(annotation -> isLombok(unit, annotation, "ToString.Include"));
		}

		final var excludedByName = options.contains("exclude") && options.contains("\"" + field.getName() + "\"");

		return !excludedByName
			&& annotations.stream().noneMatch(annotation -> isLombok(unit, annotation, "ToString.Exclude"));
	}

	private static boolean isLombok(CompilationUnitTree unit, AnnotationTree annotation, String name) {
		final var written = annotation.getAnnotationType().toString();

		if (written.equals("lombok." + name)) {
			return true;
		}

		final var outermost = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;

		return written.equals(name) && unit.getImports().stream()
			.map(ImportTree::getQualifiedIdentifier)
			.map(Object::toString)
			.anyMatch(imported -> imported.equals("lombok." + outermost) || imported.equals("lombok.*"));
	}

	private static List<Path> sourceFilesUnder(Path root) throws IOException {
		if (!Files.exists(root)) {
			return List.of();
		}

		try (Stream<Path> paths = Files.walk(root)) {
			return paths
				.filter(Files::isRegularFile)
				.filter(path -> path.getFileName().toString().endsWith(".java"))
				.toList();
		}
	}

	static Path sourceRoot() {
		final var workingDirectory = Paths.get("").toAbsolutePath();
		final var moduleSourceRoot = workingDirectory.resolve("src/main/java");

		if (Files.exists(moduleSourceRoot)) {
			return moduleSourceRoot;
		}

		final var repositorySourceRoot = workingDirectory.resolve("dcb/src/main/java");

		if (Files.exists(repositorySourceRoot)) {
			return repositorySourceRoot;
		}

		throw new IllegalStateException("Could not find production source root from " + workingDirectory);
	}
}
