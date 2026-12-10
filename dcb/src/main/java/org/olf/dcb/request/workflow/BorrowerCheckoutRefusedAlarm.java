package org.olf.dcb.request.workflow;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.svc.AlarmsService;

import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import services.k_int.utils.UUIDUtils;

/**
 * Raised when the patron's own library refuses the checkout DCB makes there for a loan that has
 * already happened elsewhere, at the pickup library or a walk-up supplier. That library then has
 * no record of the loan until its staff check the item out by hand.
 */
@Slf4j
@Singleton
public class BorrowerCheckoutRefusedAlarm {
	public static final String CODE_PREFIX = "SYSTEM.REQ-WORKFLOW.BORROWER-CHECKOUT-REFUSED.";
	// The same lifetime as the other accumulating alarms; each occurrence extends it
	private static final Duration LIFETIME = Duration.ofDays(5);

	private final AlarmsService alarmsService;

	public BorrowerCheckoutRefusedAlarm(AlarmsService alarmsService) {
		this.alarmsService = alarmsService;
	}

	// One alarm per borrowing Host LMS; up to 100 request ids accumulate inside it. Staff open the
	// request in DCB Admin, so the id is all it carries.
	public Mono<Void> raise(String borrowingHostLmsCode, UUID patronRequestId) {
		final var alarmCode = CODE_PREFIX + borrowingHostLmsCode;

		return alarmsService.raiseAccumulating(Alarm.builder()
					.id(UUIDUtils.generateAlarmId(alarmCode))
					.code(alarmCode)
					.expires(Instant.now().plus(LIFETIME))
					.build(),
				"patronRequestIds", String.valueOf(patronRequestId))
			.onErrorResume(error -> {
				log.warn("Unable to raise {} for PR {}", alarmCode, patronRequestId, error);
				return Mono.empty();
			});
	}
}
