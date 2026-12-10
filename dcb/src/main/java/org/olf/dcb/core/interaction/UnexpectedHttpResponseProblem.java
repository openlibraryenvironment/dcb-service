package org.olf.dcb.core.interaction;

import static io.micronaut.core.util.StringUtils.isEmpty;
import static io.micronaut.core.util.StringUtils.isNotEmpty;
import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

import org.zalando.problem.ThrowableProblem;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.exceptions.ReadTimeoutException;

public class UnexpectedHttpResponseProblem extends AbstractHttpResponseProblem {
	// A request that timed out may still have been carried out. This problem keeps no cause, so a
	// timeout survives the wrapping only as this parameter.
	public static final String OUTCOME = "outcome";
	public static final String UNKNOWN_TIMEOUT = "UNKNOWN_TIMEOUT";
	public static final String HOST_LMS_CODE = "hostLmsCode";

	public static <T> ThrowableProblem unexpectedResponseProblem(
		HttpClientResponseException responseException, HttpRequest<T> request, String hostLmsCode) {

		return unexpectedResponseProblem(responseException, request, hostLmsCode, null);
	}

	/** Built for one attempt of a call started with {@link UnansweredCalls#asOneCall}, when {@code call} is given. */
	public static <T> ThrowableProblem unexpectedResponseProblem(HttpClientResponseException responseException,
		HttpRequest<T> request, String hostLmsCode, @Nullable UnansweredCalls.Attempts call) {

		return new UnexpectedHttpResponseProblem(responseException, request, hostLmsCode, call);
	}

	private UnexpectedHttpResponseProblem(HttpClientResponseException responseException,
		HttpRequest<?> request, String hostLmsCode, @Nullable UnansweredCalls.Attempts call) {

		super(determineTitle(hostLmsCode, request), null, responseException, request);

		if (call != null) {
			call.attempted(request, responseException);
		}
	}

	public static <T> ThrowableProblem unexpectedResponseProblem(
		Throwable throwable, HttpRequest<T> request, String hostLmsCode) {

		return unexpectedResponseProblem(throwable, request, hostLmsCode, null);
	}

	/** Built for one attempt of a call started with {@link UnansweredCalls#asOneCall}, when {@code call} is given. */
	public static <T> ThrowableProblem unexpectedResponseProblem(Throwable throwable, HttpRequest<T> request,
		String hostLmsCode, @Nullable UnansweredCalls.Attempts call) {

		return new UnexpectedHttpResponseProblem(throwable, request, hostLmsCode, call);
	}

	protected UnexpectedHttpResponseProblem(Throwable throwable,
		HttpRequest<?> request, String hostLmsCode) {

		this(throwable, request, hostLmsCode, null);
	}

	// Counted here rather than in the factory, so a subclass built directly is counted too. Within one
	// call the attempt goes to the call instead, which counts once however many attempts it took
	protected UnexpectedHttpResponseProblem(Throwable throwable,
		HttpRequest<?> request, String hostLmsCode, @Nullable UnansweredCalls.Attempts call) {

		super(determineTitle(hostLmsCode, request), null, throwable, request,
			isTimeout(throwable) ? unknownOutcome(hostLmsCode) : Map.of());

		if (call != null) {
			call.attempted(request, throwable);
		} else {
			UnansweredCalls.reportIfUnanswered(hostLmsCode, request, throwable);
		}
	}

	private static Map<String, Object> unknownOutcome(String hostLmsCode) {
		return isEmpty(hostLmsCode)
			? Map.of(OUTCOME, UNKNOWN_TIMEOUT)
			: Map.of(OUTCOME, UNKNOWN_TIMEOUT, HOST_LMS_CODE, hostLmsCode);
	}

	/** The library system that left a call unanswered, when the problem recording it names one. */
	public static Optional<String> unansweredHostLmsCode(Throwable error) {
		return CauseChain.of(error).stream()
			.filter(cause -> cause instanceof ThrowableProblem problem
				&& problem.getParameters() != null
				&& UNKNOWN_TIMEOUT.equals(problem.getParameters().get(OUTCOME)))
			.map(cause -> ((ThrowableProblem) cause).getParameters().get(HOST_LMS_CODE))
			.filter(String.class::isInstance)
			.map(String.class::cast)
			.findFirst();
	}

	/**
	 * Whether the remote system may have acted on a request that failed with this error: a timeout
	 * anywhere in its cause chain, or a problem recording one.
	 */
	public static boolean hasUnknownOutcome(Throwable error) {
		return anyInCauseChain(error, cause -> isTimeoutItself(cause)
			|| (cause instanceof ThrowableProblem problem
				&& problem.getParameters() != null
				&& UNKNOWN_TIMEOUT.equals(problem.getParameters().get(OUTCOME))));
	}

	private static boolean isTimeout(Throwable error) {
		return anyInCauseChain(error, UnexpectedHttpResponseProblem::isTimeoutItself);
	}

	private static boolean isTimeoutItself(Throwable error) {
		return error instanceof ReadTimeoutException || error instanceof TimeoutException;
	}

	private static boolean anyInCauseChain(Throwable error, Predicate<Throwable> test) {
		return CauseChain.of(error).stream().anyMatch(test);
	}

	private static String determineTitle(String hostLmsCode, HttpRequest<?> request) {
		if (isEmpty(hostLmsCode) && request == null) {
			return "Unexpected response received for unknown request or Host LMS";
		}

		if (isNotEmpty(hostLmsCode)) {
			return "Unexpected response from Host LMS: \"%s\"".formatted(hostLmsCode);
		} else {
			return "Unexpected response from: %s %s".formatted(
				getValueOrNull(request, HttpRequest::getMethodName),
				getValueOrNull(request, HttpRequest::getPath));
		}
	}

	@Override
	public String toString() {
		return String.format("%s\nParameters:%s ", getTitle(), getParameters());
	}
}
