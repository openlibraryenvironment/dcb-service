package org.olf.dcb.test;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.BeforeTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.olf.dcb.request.workflow.PatronRequestWorkflowService;
import org.slf4j.LoggerFactory;

/** Lets detached workflows finish before the test resets fixtures or closes DCB. */
public class PatronWorkflowCompletion implements BeforeTestExecutionCallback, AfterTestExecutionCallback {
	private static final ExtensionContext.Namespace NAMESPACE =
		ExtensionContext.Namespace.create(PatronWorkflowCompletion.class);
	private static final Logger WORKFLOW_LOGGER =
		(Logger) LoggerFactory.getLogger(PatronRequestWorkflowService.class);

	@Override
	public void beforeTestExecution(ExtensionContext context) {
		final var workflows = new PendingWorkflows();
		workflows.start();
		WORKFLOW_LOGGER.addAppender(workflows);
		context.getStore(NAMESPACE).put(PendingWorkflows.class, workflows);
	}

	@Override
	public void afterTestExecution(ExtensionContext context) {
		final var workflows = context.getStore(NAMESPACE).remove(PendingWorkflows.class, PendingWorkflows.class);
		try {
			if (!workflows.active.isEmpty()) {
				await().pollDelay(Duration.ZERO).atMost(Duration.ofSeconds(30)).untilAsserted(() ->
					assertThat("Background patron workflows have finished", workflows.active.keySet(), empty()));
			}
		} finally {
			WORKFLOW_LOGGER.detachAppender(workflows);
			workflows.stop();
		}
	}

	private static class PendingWorkflows extends AppenderBase<ILoggingEvent> {
		private final ConcurrentHashMap<UUID, Integer> active = new ConcurrentHashMap<>();

		@Override
		protected void append(ILoggingEvent event) {
			final var arguments = event.getArgumentArray();
			if (arguments == null || arguments.length == 0 || !(arguments[0] instanceof UUID requestId)) {
				return;
			}

			// DCB's workflow logging brackets the detached subscription, including
			// the final database write that can follow the visible terminal status.
			switch (event.getMessage()) {
				case "WORKFLOW initiate({})" -> active.merge(requestId, 1, Integer::sum);
				case "WORKFLOW Completed processing for {}" ->
					active.computeIfPresent(requestId, (id, count) -> count == 1 ? null : count - 1);
			}
		}
	}
}
