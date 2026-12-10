package org.olf.dcb.graphql;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.olf.dcb.graphql.GraphQLSecurityContextCustomizer.AGENCY_CODES;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.olf.dcb.test.DcbTest;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import jakarta.inject.Inject;

@DcbTest
class DataChangeLogPageSizeTests {
	@Inject
	GraphQL graphQL;

	@Test
	void aPageOfOneThousandIsServed() {
		final var result = page(1000);

		assertThat(result.getErrors().toString(), result.getErrors().isEmpty(), is(true));
	}

	@Test
	void aPageOverOneThousandIsRefused() {
		assertThat(page(1001).getErrors().toString(), containsString("pagesize must be between 1 and 1000"));
	}

	private ExecutionResult page(int size) {
		return graphQL.execute(ExecutionInput.newExecutionInput()
			.query("query($size: Int, $query: String) { dataChangeLog(pagesize: $size, query: $query) { totalSize } }")
			.variables(Map.of("size", size, "query", "id:" + UUID.randomUUID()))
			.graphQLContext(Map.of("roles", List.of("ADMIN"), "userName", "reader", AGENCY_CODES, List.of()))
			.build());
	}
}
