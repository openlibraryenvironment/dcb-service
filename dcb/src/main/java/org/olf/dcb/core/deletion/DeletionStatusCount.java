package org.olf.dcb.core.deletion;

import io.micronaut.serde.annotation.Serdeable;

/** How many blocking requests are in one status, and how many of those have not changed in 90 days. */
@Serdeable
public record DeletionStatusCount(String status, long count, long unchangedFor90Days) {
}
