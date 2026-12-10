package org.olf.dcb.core.interaction;

/**
 * Marks an error a library's system raised when it refused to delete a record because a hold is
 * still on it. Cleanup reports such a refusal as its own reason, whichever system raised it.
 */
public interface RecordOnHoldRefusal {
}
