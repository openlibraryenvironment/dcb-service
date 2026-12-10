package org.olf.dcb.core.interaction.sierra;

import static org.olf.dcb.core.model.DerivedLoanPolicy.GENERAL;
import static org.olf.dcb.core.model.DerivedLoanPolicy.UNKNOWN;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

import org.olf.dcb.core.interaction.LocationLoanPolicyMap;
import org.olf.dcb.core.model.Alarm;
import org.olf.dcb.core.model.DerivedLoanPolicy;
import org.olf.dcb.core.model.HostLms;
import org.olf.dcb.core.svc.AlarmsService;

import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import services.k_int.utils.UUIDUtils;

/**
 * The loan policy DCB applies to a Sierra item, worked out from the item's location code.
 * <p>
 * The answer comes from the Host LMS setting {@value #SETTING}, a map from location code to a
 * {@link DerivedLoanPolicy} name. This class is the only place that knows that: moving the answer
 * to reference value mappings changes {@link #forHostLms} and nothing that calls it.
 * <p>
 * An unmapped location, or no setting, lends under GENERAL. A mapped location lends under its
 * policy. A stored value DCB cannot apply gives UNKNOWN and raises one alarm per Host LMS.
 */
@Slf4j
@Singleton
public class SierraLocationLoanPolicy {
	public static final String SETTING = "location-loan-policies";

	/** Sierra's location codes are lower case and may arrive with trailing spaces. */
	public static final UnaryOperator<String> MATCHING_KEY = code -> code.strip().toLowerCase(Locale.ROOT);

	private final AlarmsService alarmsService;

	public SierraLocationLoanPolicy(AlarmsService alarmsService) {
		this.alarmsService = alarmsService;
	}

	/** Read once per client, so mapping each copy costs one map lookup. */
	public Mono<ForHostLms> forHostLms(HostLms hostLms) {
		return Mono.fromSupplier(() -> new ForHostLms(hostLms.getCode(),
			hostLms.getClientConfig() == null ? null : hostLms.getClientConfig().get(SETTING)));
	}

	/** {@code alarm} records an invalid setting; the caller subscribes it as part of its own chain. */
	public record Decision(DerivedLoanPolicy policy, List<String> decisionLogEntries, Mono<Void> alarm) {
		Decision(DerivedLoanPolicy policy, List<String> decisionLogEntries) {
			this(policy, decisionLogEntries, Mono.empty());
		}
	}

	private record Entry(String configuredValue, @Nullable DerivedLoanPolicy policy) { }

	public final class ForHostLms {
		private final String hostLmsCode;
		private final boolean unreadable;
		private final Map<String, Entry> byLocation;
		// Bounded by the setting's invalid entries: one alarm write for each, per client, not per copy
		private final Set<String> alarmed = ConcurrentHashMap.newKeySet();

		private ForHostLms(String hostLmsCode, @Nullable Object setting) {
			this.hostLmsCode = hostLmsCode;
			this.unreadable = setting != null && !(setting instanceof Map);
			this.byLocation = setting instanceof Map<?, ?> map ? entries(map) : Map.of();
		}

		public Decision policyFor(@Nullable String locationCode) {
			if (unreadable) {
				return unknown(SETTING, "not a map", "LoanPolicy UNKNOWN because " + SETTING
					+ " is not a map from location code to loan policy");
			}

			final var entry = locationCode == null ? null : byLocation.get(MATCHING_KEY.apply(locationCode));

			if (entry == null) {
				return new Decision(GENERAL, List.of());
			}

			if (entry.policy() == null) {
				return unknown(locationCode, entry.configuredValue(), "LoanPolicy UNKNOWN because " + SETTING
					+ " maps location " + locationCode + " to " + entry.configuredValue() + ", which is not a loan policy");
			}

			return new Decision(entry.policy(), List.of("LoanPolicy " + entry.policy() + " because location "
				+ locationCode + " is mapped to it in " + SETTING));
		}

		private Decision unknown(String invalidKey, String configuredValue, String reason) {
			final Mono<Void> alarm = Mono.defer(() -> {
				if (!alarmed.add(invalidKey)) {
					return Mono.empty();
				}

				log.warn("Invalid Sierra location loan policy [{}] for Host LMS [{}], location [{}]; using UNKNOWN",
					configuredValue, hostLmsCode, invalidKey);

				return raiseInvalidLocationLoanPolicyAlarm(hostLmsCode, invalidKey, configuredValue);
			});

			return new Decision(UNKNOWN, List.of(reason), alarm);
		}
	}

	// Two codes Sierra would treat as one location are an invalid entry, as LocationLoanPolicyMap reports them
	private static Map<String, Entry> entries(Map<?, ?> setting) {
		final var byLocation = new HashMap<String, Entry>();
		final Set<String> ambiguous = new HashSet<>();

		setting.forEach((location, configured) -> {
			if (!(location instanceof String code) || code.isBlank()) {
				return;
			}

			final var key = MATCHING_KEY.apply(code);
			final var configuredValue = String.valueOf(configured);
			final Optional<DerivedLoanPolicy> policy = LocationLoanPolicyMap.allowedPolicy(configured);

			if (byLocation.putIfAbsent(key, new Entry(configuredValue, policy.orElse(null))) != null) {
				ambiguous.add(key);
			}
		});

		ambiguous.forEach(key -> byLocation.put(key, new Entry("more than one policy", null)));

		return Map.copyOf(byLocation);
	}

	private Mono<Void> raiseInvalidLocationLoanPolicyAlarm(String hostLmsCode, String locationCode,
		String configuredValue) {

		final var alarmCode = "ILS." + hostLmsCode + ".SIERRA_INVALID_LOCATION_LOAN_POLICY";

		return alarmsService.raiseAccumulating(Alarm.builder()
				.id(UUIDUtils.generateAlarmId(alarmCode))
				.code(alarmCode)
				.expires(Instant.now().plus(Duration.ofDays(5)))
				.build(),
			"invalidLocationLoanPolicies", locationCode + "=" + configuredValue)
			.onErrorResume(error -> {
				log.warn("Unable to record invalid Sierra location loan policy against {}", alarmCode, error);
				return Mono.empty();
			});
	}
}
