package org.olf.dcb.core.deletion;

import io.micronaut.serde.annotation.Serdeable;

/** What happens to the settled requests a deleted library took part in. Deleting them is not offered. */
@Serdeable
public enum FinishedRequestHandling {
	KEEP,
	ANONYMISE
}
