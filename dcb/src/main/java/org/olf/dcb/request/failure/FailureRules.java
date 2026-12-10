package org.olf.dcb.request.failure;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.serde.ObjectMapper;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Singleton;

/**
 * The cause rules in {@code failure/failure-causes.json}, ported from the error overview the support
 * team runs. A rule matches when any of its atoms does: the text at a path equals a value, or is
 * LIKE it in SQL's sense.
 */
@Singleton
public class FailureRules {
	private static final String RESOURCE = "classpath:failure/failure-causes.json";

	private final ObjectMapper objectMapper;
	private final List<CompiledRule> auditRules;
	private final List<CompiledRule> requestRules;

	public FailureRules(ObjectMapper objectMapper, ResourceResolver resourceResolver) {
		this.objectMapper = objectMapper;

		final var ruleSet = load(objectMapper, resourceResolver);

		this.auditRules = ruleSet.audit().stream().map(CompiledRule::of).toList();
		this.requestRules = ruleSet.request().stream().map(CompiledRule::of).toList();
	}

	Optional<FailureCause> matchAudit(JsonNode auditEntry) {
		return firstMatch(auditRules, auditEntry);
	}

	Optional<FailureCause> matchRequest(JsonNode request) {
		return firstMatch(requestRules, request);
	}

	/** Every cause, for a vocabulary listing. */
	public List<FailureCause> allCauses() {
		return java.util.stream.Stream.concat(auditRules.stream(), requestRules.stream())
			.map(CompiledRule::cause)
			.distinct()
			.toList();
	}

	JsonNode toTree(Object value) {
		try {
			return objectMapper.writeValueToTree(value);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private Optional<FailureCause> firstMatch(List<CompiledRule> rules, JsonNode root) {
		return rules.stream()
			.filter(rule -> rule.atoms().stream().anyMatch(atom -> atom.matches(textAt(root, atom.path()))))
			.map(CompiledRule::cause)
			.findFirst();
	}

	// As Postgres ->> reads it: an object or array as its JSON text, a scalar as itself, and a string
	// that holds JSON is entered when the path goes on into it
	@Nullable
	private String textAt(JsonNode root, List<String> path) {
		JsonNode node = root;

		for (final var step : path) {
			if (node == null || node.isNull()) {
				return null;
			}

			if (node.isString()) {
				node = parse(node.getStringValue());
				if (node == null) {
					return null;
				}
			}

			node = node.isArray() && step.chars().allMatch(Character::isDigit)
				? (Integer.parseInt(step) < node.size() ? node.get(Integer.parseInt(step)) : null)
				: node.get(step);
		}

		if (node == null || node.isNull()) {
			return null;
		}

		if (node.isString()) {
			return node.getStringValue();
		}

		if (node.isNumber() || node.isBoolean()) {
			return node.coerceStringValue();
		}

		try {
			return objectMapper.writeValueAsString(node);
		} catch (IOException e) {
			return null;
		}
	}

	@Nullable
	private JsonNode parse(String text) {
		try {
			return objectMapper.readValue(text, JsonNode.class);
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	private static RuleSet load(ObjectMapper objectMapper, ResourceResolver resourceResolver) {
		try (var stream = resourceResolver.getResourceAsStream(RESOURCE)
			.orElseThrow(() -> new IllegalStateException("Missing " + RESOURCE))) {

			return objectMapper.readValue(stream, RuleSet.class);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@Serdeable
	record RuleSet(List<Rule> audit, List<Rule> request) { }

	@Serdeable
	record Rule(String key, String label, FailureCode code, @Nullable String ticket, List<Atom> any) { }

	@Serdeable
	record Atom(List<String> path, String op, String value) { }

	private record CompiledAtom(List<String> path, @Nullable Pattern like, String value) {
		boolean matches(@Nullable String text) {
			return text != null && (like != null ? like.matcher(text).matches() : text.equals(value));
		}
	}

	private record CompiledRule(FailureCause cause, List<CompiledAtom> atoms) {
		static CompiledRule of(Rule rule) {
			return new CompiledRule(new FailureCause(rule.key(), rule.label(), rule.code(), rule.ticket()),
				rule.any().stream()
					.map(atom -> new CompiledAtom(atom.path(), "like".equals(atom.op()) ? likePattern(atom.value()) : null,
						atom.value()))
					.toList());
		}
	}

	static Pattern likePattern(String like) {
		final var regex = new StringBuilder();

		for (final var ch : like.toCharArray()) {
			switch (ch) {
				case '%' -> regex.append(".*");
				case '_' -> regex.append('.');
				default -> regex.append(Pattern.quote(String.valueOf(ch)));
			}
		}

		return Pattern.compile(regex.toString(), Pattern.DOTALL);
	}
}
