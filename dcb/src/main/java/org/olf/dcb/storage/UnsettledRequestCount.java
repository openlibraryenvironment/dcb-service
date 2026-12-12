package org.olf.dcb.storage;

import io.micronaut.core.annotation.Creator;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.serde.annotation.Serdeable;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** How many requests in one status still involve an agency, and how many of them have not changed lately. */
@Data
@NoArgsConstructor(onConstructor_ = @Creator())
@AllArgsConstructor
@Introspected
@Serdeable
public class UnsettledRequestCount {
	private String statusCode;
	private Long count;
	private Long unchangedCount;
}
