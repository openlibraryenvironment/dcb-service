package org.olf.dcb.core.interaction.sierra;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.client.exceptions.HttpClientResponseException;

/**
 * What a failed Sierra call leaves in the problem it raises, and so in a request's audit and in
 * any log of that problem: the method, the path without its query string, the status and
 * Sierra's own error fields. Query strings and bodies are left out, because a patron lookup
 * carries the barcode in its query, a validation or checkout carries the PIN in its body and a
 * hold carries a note naming the patron.
 */
final class SierraErrorRecord {
	// Sierra checks an item in by its barcode, which it takes in the path
	private static final Pattern CHECK_IN_BARCODE = Pattern.compile("(/items/checkouts/)[^/]+$");
	private static final String BARCODE_WITHHELD = "$1barcode-withheld";

	private static final List<String> SIERRA_ERROR_FIELDS
		= List.of("code", "specificCode", "httpStatus", "name", "description");

	private static final String BODY_WITHHELD = "Withheld: not a Sierra error";

	private SierraErrorRecord() { }

	static String path(HttpRequest<?> request) {
		return CHECK_IN_BARCODE.matcher(request.getPath()).replaceFirst(BARCODE_WITHHELD);
	}

	static MutableHttpRequest<?> request(HttpRequest<?> request) {
		final var uri = request.getUri();

		final var origin = uri.getHost() == null ? ""
			: uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());

		return HttpRequest.create(request.getMethod(), origin + path(request));
	}

	static HttpClientResponseException response(HttpClientResponseException error) {
		final MutableHttpResponse<Object> recorded = HttpResponse.status(error.code(), error.reason());

		return new HttpClientResponseException(error.reason(),
			recordedBody(error.getResponse()).<HttpResponse<?>>map(recorded::body).orElse(recorded));
	}

	private static Optional<Object> recordedBody(HttpResponse<?> response) {
		final var json = response.getBody(Argument.mapOf(String.class, Object.class));

		if (json.isPresent()) {
			return Optional.of(sierraErrorFieldsOf(json.get()));
		}

		return response.getBody(String.class)
			.filter(body -> !body.isBlank())
			.map(body -> BODY_WITHHELD);
	}

	private static Map<String, Object> sierraErrorFieldsOf(Map<String, Object> body) {
		final var fields = new LinkedHashMap<String, Object>();

		for (final var field : SIERRA_ERROR_FIELDS) {
			if (body.get(field) != null) {
				fields.put(field, body.get(field));
			}
		}

		return fields;
	}
}
