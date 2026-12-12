package org.olf.dcb.core.deletion;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public enum DeletionBlockerCode {
	REQUESTS_NOT_FINALISED,
	HOST_LMS_IN_USE,
	DELETION_RUNNING,
	DELETION_FINISHED,
	/** An agency that uses the Host LMS still supplies or borrows. */
	HOST_LMS_PARTICIPATING
}
