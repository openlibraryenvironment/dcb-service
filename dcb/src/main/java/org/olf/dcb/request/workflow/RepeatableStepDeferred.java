package org.olf.dcb.request.workflow;

/**
 * A repeatable step got no answer and will be tried again at the request's next check. Not a failure:
 * the request keeps its status.
 */
public class RepeatableStepDeferred extends RuntimeException {
	public RepeatableStepDeferred(String step, Throwable cause) {
		super("No answer while " + step + "; will try again at the next check", cause, false, false);
	}
}
