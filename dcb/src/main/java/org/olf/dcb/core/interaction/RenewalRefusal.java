package org.olf.dcb.core.interaction;

/**
 * Marks an error a library's system raised when it answered a renewal and refused it. Only such an
 * error blocks renewal at the borrowing library; any other failure to renew is treated as no answer.
 */
public interface RenewalRefusal {
}
