package org.olf.dcb.request.workflow;

import static org.olf.dcb.core.interaction.UnexpectedHttpResponseProblem.unansweredHostLmsCode;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.PatronRequestAudit;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.fulfilment.RequestWorkflowContext;
import org.olf.dcb.storage.PatronRequestAuditRepository;
import services.k_int.utils.UUIDUtils;

import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Decides what happens when a repeatable step gets no answer: the first two times the request stays
 * where it is and is tried again at its next check; the third time it goes to Error with an alarm.
 */
@Slf4j
@Singleton
public class RepeatableSteps {
	public static final String NO_ANSWER = "No answer from the library system while %s; will try again at the next check";
	public static final int MAX_UNANSWERED = 3;

	static final String ALARM_CODE = "SYSTEM.REQ-WORKFLOW.REPEATABLE_STEP_UNANSWERED";
	private static final Duration ALARM_LIFETIME = Duration.ofDays(5);

	private final PatronRequestAuditRepository auditRepository;
	private final PatronRequestAuditService patronRequestAuditService;
	private final AlarmsService alarmsService;

	public RepeatableSteps(PatronRequestAuditRepository auditRepository,
		PatronRequestAuditService patronRequestAuditService, AlarmsService alarmsService) {

		this.auditRepository = auditRepository;
		this.patronRequestAuditService = patronRequestAuditService;
		this.alarmsService = alarmsService;
	}

	/**
	 * Fails with {@link RepeatableStepDeferred} to keep the request where it is, or with the original
	 * error once the step has gone unanswered {@value #MAX_UNANSWERED} times in a row.
	 */
	public <T> Mono<T> deferOrGiveUp(PatronRequestStateTransition step, RequestWorkflowContext ctx,
		Status fromStatus, Throwable unanswered) {

		final var patronRequest = ctx.getPatronRequest();

		return Flux.from(auditRepository.findTop20ByPatronRequestOrderByAuditDateDesc(patronRequest))
			.collectList()
			.flatMap(newestFirst -> {
				final var earlier = unansweredInARow(newestFirst, step.getName(), fromStatus);

				if (earlier + 1 >= MAX_UNANSWERED) {
					return raiseAlarm(patronRequest, step, unanswered).then(Mono.<T>error(unanswered));
				}

				// The step may already have moved the request on in memory; it stays where it was
				patronRequest.setStatus(fromStatus);

				final Map<String, Object> data = new HashMap<>();
				data.put("step", step.getName());
				data.put("attempt", earlier + 1);
				data.put("error", String.valueOf(unanswered.getMessage()));

				return patronRequestAuditService.addAuditEntry(patronRequest, fromStatus, fromStatus,
						Optional.of(NO_ANSWER.formatted(step.getName())), Optional.of(data))
					.then(Mono.<T>error(new RepeatableStepDeferred(step.getName(), unanswered)));
			});
	}

	// Counted from the newest entry back to the first that is not this step going unanswered in this status
	static int unansweredInARow(List<PatronRequestAudit> newestFirst, String stepName, Status status) {
		int count = 0;

		for (final var entry : newestFirst) {
			final var description = getValueOrNull(entry, PatronRequestAudit::getBriefDescription);

			if (description != null && description.equals(NO_ANSWER.formatted(stepName)) && entry.getFromStatus() == status) {
				count++;
			} else if (entry.getFromStatus() != entry.getToStatus() || isOutcomeOf(entry, stepName)) {
				break;
			}
		}

		return count;
	}

	// The step's own completion, or a different failure, ends a run of unanswered attempts
	private static boolean isOutcomeOf(PatronRequestAudit entry, String stepName) {
		final var description = getValueOrNull(entry, PatronRequestAudit::getBriefDescription);
		return description != null && description.contains(stepName) && !description.startsWith("Action attempted");
	}

	// One alarm per library system; a timeout no problem names the system of stays under the bare code
	private Mono<Void> raiseAlarm(PatronRequest patronRequest, PatronRequestStateTransition step,
		Throwable unanswered) {

		final var alarmCode = unansweredHostLmsCode(unanswered)
			.map(hostLmsCode -> ALARM_CODE + "." + hostLmsCode)
			.orElse(ALARM_CODE);

		log.warn("{} :: patron request {} went unanswered {} times while {}", alarmCode, patronRequest.getId(),
			MAX_UNANSWERED, step.getName());

		return alarmsService.raiseAccumulating(Alarm.builder()
					.id(UUIDUtils.generateAlarmId(alarmCode))
					.code(alarmCode)
					.expires(Instant.now().plus(ALARM_LIFETIME))
					.build(),
				"patronRequestIds", String.valueOf(patronRequest.getId()))
			.onErrorResume(error -> {
				log.warn("Unable to raise {} for PR {}", alarmCode, patronRequest.getId(), error);
				return Mono.empty();
			});
	}
}
