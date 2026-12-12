package org.olf.dcb.core.svc;


import io.micronaut.data.r2dbc.operations.R2dbcOperations;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.net.URI;
import java.net.URL;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.exceptions.NoHostException;

import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.core.model.Alarm;

import org.olf.dcb.storage.AlarmRepository;
import reactor.util.function.Tuples;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Value;

import org.olf.dcb.configuration.NotificationEndpointDefinition;

@Slf4j
@Singleton
public class AlarmsService {

	private final AlarmRepository alarmRepository;

	// Default to an empty list
	// Add webhooks in environment variables as
	// DCB_GLOBAL_NOTIFICATIONS_WEBHOOKS[0]=https://example.com/notify
	List<NotificationEndpointDefinition> notificationEndpointDefinitions;

  @Value("${dcb.env.code:UNKNOWN}")
  String envCode;

	public AlarmsService(
		AlarmRepository alarmRepository,
    List<NotificationEndpointDefinition> notificationEndpointDefinitions
	){
		this.alarmRepository = alarmRepository;
    this.notificationEndpointDefinitions = notificationEndpointDefinitions;
	}

  @Transactional
	public Mono<Alarm> raise(Alarm alarm) {

		return Mono.from(alarmRepository.findById(alarm.getId()))
			.cast(Alarm.class)
			.flatMap(existingAlarm -> {
				// Update last seen on existing alarm and set most recent alarmDetails
				existingAlarm.setLastSeen(Instant.now());
				existingAlarm.setExpires(alarm.getExpires());
				existingAlarm.incrementRepeatCount();
				existingAlarm.setAlarmDetails(alarm.getAlarmDetails());
				return Mono.from(alarmRepository.update(existingAlarm)).cast(Alarm.class);
			})
			.switchIfEmpty( 
				createNewAlarm(alarm) 
					.flatMap( dbalarm -> 
						optionallyNotify(dbalarm.getCode(), "ACTIVATED")
							.map(result -> Tuples.of(dbalarm, result))
					)
					.map( tuple -> tuple.getT1() )
			);
	}	

	/**
	 * Raise an alarm that stands for a set of related occurrences, accumulating the
	 * distinct values seen under a single code.
	 * <p>
	 * Some conditions are naturally one-per-thing - an unmapped location, say - but
	 * an alarm per thing means a webhook post per thing. Bringing a shared system
	 * with sixty branches online would announce every unmapped code separately. This
	 * keeps one alarm and one notification per condition, and puts the individual
	 * values in the details where an operator can read the whole list at once.
	 * <p>
	 * The accumulated set is capped: it exists to tell an operator what to go and fix,
	 * not to be a log.
	 * <p>
	 * The merge is done by the database in a single statement rather than read into
	 * Java and written back. Callers report one occurrence at a time from concurrent
	 * per-item paths, and under that concurrency a read-modify-write loses most of
	 * the values - every writer computes its set from a stale read.
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public Mono<Void> raiseAccumulating(Alarm alarm, String detailKey, String value) {

		return Mono.from(alarmRepository.accumulateDetailValue(alarm.getId(), alarm.getCode(),
				Instant.now(), alarm.getExpires(), detailKey, value, MAX_ACCUMULATED_VALUES))
			.flatMap(inserted -> Boolean.TRUE.equals(inserted)
				// Only the call that created the alarm notifies. Every subsequent
				// occurrence is another value inside the same condition, and the point
				// of accumulating is that it does not produce another notification.
				? optionallyNotify(alarm.getCode(), "ACTIVATED").then()
				: Mono.empty());
	}

	private static final int MAX_ACCUMULATED_VALUES = 100;

  @Transactional
	public Mono<Alarm> createNewAlarm(Alarm alarm) {
		alarm.setLastSeen(Instant.now());
		alarm.setCreated(Instant.now());
		alarm.setRepeatCount(Long.valueOf(0));
		return Mono.from(alarmRepository.save(alarm));

	}

	private Mono<String> optionallyNotify(String alarmCode, String status) {
		// Work out the context of the alarm, and see if that context has 
		// email or slack notifications configured, if so send
		log.info("Optionally notify {} : {}",alarmCode,status);
		List<NotificationEndpointDefinition> combined = this.notificationEndpointDefinitions; // + any hostLms specific ones
    return optionallyNotify(combined, alarmCode, status);
  }

  private Mono<String> optionallyNotify(List<NotificationEndpointDefinition> targets, String alarmCode, String status) {
		// concatMap, not map: map built each post and never subscribed to it, so none was sent
		return Flux.fromIterable( targets )
			.concatMap( target -> {
				log.info("Publish {} {} to {}",alarmCode, status, target);

        if ( target.getProfile() == null ) {
          log.error("Missing profile {}",target);
          return Mono.<Void>empty();
        }

        return switch ( target.getProfile().toUpperCase() ) {
          case "SLACK" -> publishToWebhook(target.getUrl(), mapStringToSlackPayload("DCB-ALARM: "+envCode+" "+alarmCode+" "+status));
          case "TEAMS" -> publishToWebhook(target.getUrl(), mapStringToTeamsPayload("DCB-ALARM: "+envCode+" "+alarmCode+" "+status));
          case "LOG" -> {
            log.info("DCB-ALARM: "+envCode+" "+alarmCode+" "+status);
            yield Mono.<Void>empty();
          }
          default -> {
            log.error("Unknown profile for notification {}", target);
            yield Mono.<Void>empty();
          }
        };
			})
      .onErrorResume( error -> {
        log.error("Problem notifying alarm", error) ;
        return Mono.empty();
      } )
			.then(Mono.just("OK") );
	}

  private Map<String, Object> mapStringToTeamsPayload(String markdownText) {
      return mapStringToSlackPayload(markdownText);
  }

  private Map<String, Object> mapStringToTeamsPayload(String markdownText, Map params) {
      return mapStringToSlackPayload(markdownText, null);
  }


  private Map<String, Object> mapStringToSlackPayload(String markdownText) {
    return mapStringToSlackPayload(markdownText, null);
  }

  private Map<String, Object> mapStringToSlackPayload(String markdownText, Map<String, Object> params) {

    Map<String, Object> payload = new HashMap<String, Object>();

    payload.put("text", "DCB status message : "+envCode);
  
    List<Object> blocks = new ArrayList();

    blocks.add ( Map.of( "type", "section", "text", Map.of( "type", "mrkdwn", "text", markdownText)));

    if ( ( params != null ) && ( params.size() > 0 ) ) {

      List<Map<String,Object>> fields = new ArrayList<Map<String,Object>>();

      for ( Map.Entry e : params.entrySet() ) {
        Map<String,Object> field = new HashMap<String,Object>();
        field.put ( "type", "mrkdwn");
        field.put ( e.getKey().toString(), e.getValue() );
        fields.add(field);
      }

      blocks.add( Map.of( "type", "section", "fields", fields ) );
    }

    payload.put("blocks", blocks);

    return payload;
  }

	// Prune expired alarms
  @Transactional
	public void prune() {
    Instant now = Instant.now();

    Flux.from(alarmRepository.findByExpiresBefore(now))
				.flatMap(alarm -> 
					optionallyNotify(alarm.getCode(), "DEACTIVATED")
						.map(code -> alarmRepository.delete(alarm.getId()))
				)
        .subscribe();
	}

	/**
	 * Deletes up to {@code limit} of the alarms raised for one Host LMS, each coded
	 * {@code ILS.<code>.}, without announcing them: the Host LMS is being deleted.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Long> deleteHostLmsAlarms(String hostLmsCode, int limit) {
		return Mono.from(alarmRepository.deleteByCodePrefix("ILS." + hostLmsCode + ".", limit));
	}

  @Transactional
	public Mono<String> cancel(String code) {
		log.info("Cancel alarm: {}",code);
		return Mono.from(alarmRepository.deleteByCode(code))
			// Every passing check cancels its alarm, so only one that existed is news
			.filter(deleted -> deleted > 0)
			.flatMap(deleted -> optionallyNotify(code, "DEACTIVATED"))
			.thenReturn( code );
	}

  public Mono<Void> simpleAnnounce(String markdownMessage) {
    return simpleAnnounce(markdownMessage, null);
  }

  /**
   * Post a simple string message to all system webhooks
   */
  public Mono<Void> simpleAnnounce(String markdownMessage, Map params) {
		return Flux.fromIterable( notificationEndpointDefinitions )
      .flatMap( target -> 
        switch ( target.getProfile() ) {
          case "SLACK" -> publishToWebhook(target.getUrl(), mapStringToSlackPayload(markdownMessage, params));
          case "TEAMS" -> publishToWebhook(target.getUrl(), mapStringToTeamsPayload(markdownMessage, params));
          case "LOG" -> {
            log.info("ANNOUNCE {}",markdownMessage);
            yield Mono.empty();
          }
          default -> {
            log.error("Unknown profile for notification {}", target);
            yield Mono.empty();
          }
        })
      .collectList()
      .then();

  }

	public Mono<Void> publishToWebhook(String url, Map<String,Object> payload) {
		// This is where you get HttpClient programmatically
    if ( ( url == null ) ||
         ( url.trim().length() == 0 ) ) {
      log.error("publish to webhook called with empty URL");
      return Mono.empty();
    }

		try {
			log.info("Announce alarm on webhook at {}", hostOf(url));

			HttpRequest<Map<String, Object>> request = HttpRequest
				.POST(url, payload)
				.contentType(MediaType.APPLICATION_JSON_TYPE);

			// One client per post, closed once the post completes
			return Mono.using(() -> HttpClient.create(new URL(url)),
					client -> Mono.from(client.exchange(request)),
					AlarmsService::closeQuietly)
				.onErrorResume( e -> {
					// Handle the error gracefully, log or return fallback
					log.error("Unable to post to webhook at {}: {}", hostOf(url), describe(e));
					return Mono.empty(); // or a fallback Mono.just(...)
				})
        .doOnNext(next -> log.debug("Webhook called {}", next) )
				.then();
		}
		catch ( Exception e ) {
      log.warn("Problem trying to announce alarm on webhook at {}: {}", hostOf(url), describe(e));
			return Mono.empty();
		}
	}

	private static void closeQuietly(HttpClient client) {
		try {
			client.close();
		}
		catch (Exception e) {
			log.warn("Problem closing webhook client", e);
		}
	}

	// The host only: the rest of a webhook URL is its secret
	static String hostOf(String url) {
		try {
			final var host = URI.create(url).getHost();

			return host != null ? host : "an unreadable address";
		}
		catch (IllegalArgumentException unreadable) {
			return "an unreadable address";
		}
	}

	// Not the message: a malformed URL's message repeats the URL
	private static String describe(Throwable error) {
		return error instanceof HttpClientResponseException response
			? "HTTP " + response.getStatus().getCode()
			: error.getClass().getSimpleName();
	}

  public void debugConfig() {
    for ( NotificationEndpointDefinition defn : notificationEndpointDefinitions ) {
      log.info("NOTIFICATION ENDPOINT: {}",defn);
    }
  }

  public List<NotificationEndpointDefinition> getEndpoints() {
    return notificationEndpointDefinitions;
  }
}
