package org.olf.dcb.request.review;

import static org.olf.dcb.core.model.PatronRequest.Status.CONFIRMED;
import static org.olf.dcb.core.model.PatronRequest.Status.ERROR;
import static org.olf.dcb.core.model.PatronRequest.Status.REQUEST_PLACED_AT_SUPPLYING_AGENCY;
import static org.olf.dcb.utils.PropertyAccessUtils.getValue;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.olf.dcb.core.model.PatronRequest;
import org.olf.dcb.core.model.PatronRequest.Status;
import org.olf.dcb.core.model.SupplierRequest;
import org.olf.dcb.request.failure.FailureCause;
import org.olf.dcb.request.failure.FailureClassification;
import org.olf.dcb.request.failure.FailureClassifier;
import org.olf.dcb.request.failure.FailureCode;
import org.olf.dcb.request.fulfilment.PatronRequestAuditService;
import org.olf.dcb.request.resolution.SupplierRequestService;
import org.olf.dcb.request.review.FailedRequestReview.Action;
import org.olf.dcb.request.review.FailedRequestReview.Failure;
import org.olf.dcb.request.review.FailedRequestReview.PlannedCall;
import org.olf.dcb.request.review.FailedRequestReview.Recommendation;
import org.olf.dcb.storage.PatronRequestRepository;
import org.zalando.problem.Problem;

import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;

/**
 * Reviews a request in Error: reads both libraries, classifies the failure and recommends one action.
 * Writes one line to the request's history and flags it as needing attention, nothing else.
 */
@Singleton
public class FailedRequestReviewService {
	private static final Set<Status> BEFORE_A_LENDER_HOLD = Set.of(Status.SUBMITTED_TO_DCB, Status.PATRON_VERIFIED,
		Status.RESOLVED, Status.NOT_SUPPLIED_CURRENT_SUPPLIER);

	private final PatronRequestRepository patronRequestRepository;
	private final SupplierRequestService supplierRequestService;
	private final LibraryRecordReader libraryRecordReader;
	private final FailureClassifier failureClassifier;
	private final PatronRequestAuditService patronRequestAuditService;
	private final Clock clock;

	public FailedRequestReviewService(PatronRequestRepository patronRequestRepository,
		SupplierRequestService supplierRequestService, LibraryRecordReader libraryRecordReader,
		FailureClassifier failureClassifier, PatronRequestAuditService patronRequestAuditService) {

		this.patronRequestRepository = patronRequestRepository;
		this.supplierRequestService = supplierRequestService;
		this.libraryRecordReader = libraryRecordReader;
		this.failureClassifier = failureClassifier;
		this.patronRequestAuditService = patronRequestAuditService;
		this.clock = Clock.systemUTC();
	}

	public Mono<FailedRequestReview> review(UUID patronRequestId, String reviewer) {
		return Mono.from(patronRequestRepository.findById(patronRequestId))
			.switchIfEmpty(Mono.error(() -> notReviewable(patronRequestId, "No request has this id")))
			.flatMap(patronRequest -> patronRequest.getStatus() != ERROR
				? Mono.error(notReviewable(patronRequestId, "Only a request in Error can be reviewed; this one is "
					+ patronRequest.getStatus()))
				: read(patronRequest))
			.flatMap(review -> record(review, reviewer).thenReturn(review));
	}

	/** Reads both libraries and works out the recommendation, without writing anything. */
	public Mono<FailedRequestReview> read(PatronRequest patronRequest) {
		final var readAt = Instant.now(clock);

		final Mono<java.util.Optional<SupplierRequest>> supplier = supplierRequestService
			.findActiveSupplierRequestFor(patronRequest).map(java.util.Optional::of)
			.defaultIfEmpty(java.util.Optional.empty());

		return Mono.zip(supplier, failureClassifier.classify(patronRequest)
				.defaultIfEmpty(new FailureClassification(FailureCause.UNCLASSIFIED, null)),
				libraryRecordReader.readBorrower(patronRequest))
			.flatMap(read -> read.getT1()
				.filter(supplierRequest -> supplierRequest.getLocalId() != null)
				.map(supplierRequest -> libraryRecordReader.readLender(supplierRequest)
					.map(lender -> build(patronRequest, readAt, read.getT2(), lender, read.getT3())))
				.orElseGet(() -> Mono.just(build(patronRequest, readAt, read.getT2(), null, read.getT3()))));
	}

	FailedRequestReview build(PatronRequest patronRequest, Instant readAt, FailureClassification classification,
		@Nullable LenderRecords lender, BorrowerRecords borrower) {

		final var failure = new Failure(name(patronRequest.getPreviousStatus()), classification.cause().key(),
			classification.cause().label(), classification.code(), classification.failedAt(),
			patronRequest.getErrorMessage());

		return new FailedRequestReview(patronRequest.getId(), readAt, failure, lender, borrower,
			situation(lender, borrower), recommend(patronRequest, classification.code(), lender, borrower));
	}

	private Recommendation recommend(PatronRequest patronRequest, FailureCode code,
		@Nullable LenderRecords lender, BorrowerRecords borrower) {

		if ((lender != null && !lender.wasRead()) || !borrower.wasRead()) {
			final var library = lender != null && !lender.wasRead() ? lender.lender() : borrower.hostLmsCode();

			return new Recommendation(Action.WAIT, null,
				"DCB could not read %s, so it cannot tell where things stand. Nothing has been changed; review again when it answers."
					.formatted(library), List.of(), List.of(), null);
		}

		final var hasLeft = lender != null && lender.hasLeft();
		final var previous = patronRequest.getPreviousStatus();

		if (previous == null) {
			return hasLeft
				? new Recommendation(Action.WAIT, null,
					"The request has no step to retry from, and the item has left %s. Contact %s about its return."
						.formatted(lender.lender(), lender.lender()), List.of(), keeps(lender, borrower), null)
				: cleanup(lender, borrower, "The request has no step to retry from.");
		}

		if (!hasLeft && code == FailureCode.LIBRARY_LIMIT_REACHED) {
			return cleanup(lender, borrower,
				"Retrying would fail the same way until the patron's library changes its request limit.");
		}

		return retry(previous, lender, borrower);
	}

	private Recommendation retry(Status from, @Nullable LenderRecords lender, BorrowerRecords borrower) {
		final var willDo = new ArrayList<PlannedCall>();
		final var keeps = keeps(lender, borrower);
		final var borrowerName = getValue(borrower.hostLmsCode(), "the patron's library");
		final String summary;

		if (lender != null && lender.isHoldGone() && (from == CONFIRMED || from == REQUEST_PLACED_AT_SUPPLYING_AGENCY)) {
			willDo.add(new PlannedCall("DCB", "Look for another library to lend the item, and place a hold there"));
			summary = "%s no longer has a hold for this request, so DCB moves on to the next lender.".formatted(lender.lender());
		} else if (BEFORE_A_LENDER_HOLD.contains(from)) {
			willDo.add(new PlannedCall("DCB", "Check the patron again and choose a lender"));
			willDo.add(new PlannedCall("The chosen lender", "Place a hold for the item"));
			summary = "DCB repeats the step that failed: choosing a lender and placing its hold.";
		} else if (from == REQUEST_PLACED_AT_SUPPLYING_AGENCY) {
			willDo.add(new PlannedCall(lenderName(lender), "Read the hold again and wait for it to be confirmed"));
			summary = "DCB reads the lender's hold again. Nothing is placed or created.";
		} else if (from == CONFIRMED) {
			final var barcode = lender != null ? getValue(lender.itemBarcode(), "unknown") : "unknown";

			if (!borrower.hasTemporaryItem()) {
				willDo.add(new PlannedCall(borrowerName,
					"Create a temporary record and item carrying %s's barcode %s".formatted(lenderName(lender), barcode)));
			}

			if (!borrower.hasPatronHold()) {
				willDo.add(new PlannedCall(borrowerName, "Place the patron's hold on that item"));
			}

			summary = willDo.isEmpty()
				? "Both libraries already have their records, so DCB only moves the request on. Nothing is placed twice."
				: "DCB repeats the step that failed at %s, so staff can receive the item when it arrives.".formatted(borrowerName);
		} else {
			willDo.add(new PlannedCall("%s and %s".formatted(lenderName(lender), borrowerName),
				"Read both libraries again and move the request on from %s. Item statuses may be updated; nothing is placed or created"
					.formatted(name(from))));
			summary = "DCB checks both libraries again and moves the request on.";
		}

		final var ifItFails = lender != null && lender.hasLeft()
			? "The request returns to Error. The item has left %s, so its hold is kept and the request stays flagged."
				.formatted(lender.lender())
			: "The request returns to Error, and you can review it again.";

		return new Recommendation(Action.RETRY, name(from), summary, willDo, keeps, ifItFails);
	}

	private static Recommendation cleanup(@Nullable LenderRecords lender, BorrowerRecords borrower, String why) {
		final var willDo = new ArrayList<PlannedCall>();

		if (lender != null && !lender.isHoldGone()) {
			willDo.add(new PlannedCall(lender.lender(), "Cancel hold %s".formatted(lender.holdId())));
		}

		if (borrower.hasPatronHold()) {
			willDo.add(new PlannedCall(borrower.hostLmsCode(), "Cancel the patron's hold %s".formatted(borrower.holdId())));
		}

		if (borrower.hasTemporaryItem()) {
			willDo.add(new PlannedCall(borrower.hostLmsCode(), "Delete the temporary item and record"));
		}

		willDo.add(new PlannedCall("DCB", "Finish the request"));

		return new Recommendation(Action.CLEANUP, null, "Cancel and clean up. " + why, willDo, List.of(), null);
	}

	private static List<String> keeps(@Nullable LenderRecords lender, BorrowerRecords borrower) {
		final var keeps = new ArrayList<String>();

		if (lender != null && !lender.isHoldGone()) {
			keeps.add("%s's hold %s (%s)".formatted(lender.lender(), lender.holdId(), getValue(lender.holdStatus(), "Unknown")));
		}

		if (borrower.hasTemporaryItem()) {
			keeps.add("The temporary item %s at %s".formatted(borrower.itemId(), borrower.hostLmsCode()));
		}

		if (borrower.hasPatronHold()) {
			keeps.add("The patron's hold %s at %s".formatted(borrower.holdId(), borrower.hostLmsCode()));
		}

		keeps.add("Nothing is changed at any other library");

		return keeps;
	}

	static String situation(@Nullable LenderRecords lender, BorrowerRecords borrower) {
		final String lenderPart;

		if (lender == null) {
			lenderPart = "No lender has a hold for this request yet.";
		} else if (!lender.wasRead()) {
			lenderPart = "%s could not be read.".formatted(lender.lender());
		} else if (lender.isHoldGone()) {
			lenderPart = "%s: no hold any more (%s).".formatted(lender.lender(), lender.holdStatus());
		} else if (lender.hasLeft()) {
			lenderPart = "%s: hold %s %s; the item has left (%s).".formatted(lender.lender(), lender.holdId(),
				lender.holdStatus(), lender.itemStatus());
		} else {
			lenderPart = "%s: hold %s %s; the item is still there (%s).".formatted(lender.lender(), lender.holdId(),
				lender.holdStatus(), lender.itemStatus());
		}

		final var borrowerName = getValue(borrower.hostLmsCode(), "The patron's library");

		final String borrowerPart = !borrower.wasRead()
			? "%s could not be read.".formatted(borrowerName)
			: "%s: %s, %s.".formatted(borrowerName,
				borrower.hasTemporaryItem() ? "temporary item " + borrower.itemId() : "no temporary item",
				borrower.hasPatronHold() ? "patron's hold " + borrower.holdId() : "no hold for the patron");

		return lenderPart + " " + borrowerPart;
	}

	private Mono<Void> record(FailedRequestReview review, String reviewer) {
		final var data = new HashMap<String, Object>();
		data.put("recommendedAction", review.recommendation().action().name());
		data.put("failureCause", review.failure().causeKey());

		return Mono.from(patronRequestRepository.updateNeedsAttention(review.requestId(), true))
			.then(patronRequestAuditService.addAuditEntry(review.requestId(),
				FailureClassifier.REVIEWED_BY + "%s: %s".formatted(reviewer, review.situation()), data))
			.then();
	}

	private static String lenderName(@Nullable LenderRecords lender) {
		return lender != null ? lender.lender() : "The lender";
	}

	private static String name(@Nullable Status status) {
		return status != null ? status.name() : null;
	}

	private static RuntimeException notReviewable(UUID patronRequestId, String detail) {
		return Problem.builder()
			.withTitle("This request cannot be reviewed")
			.withStatus(org.zalando.problem.Status.CONFLICT)
			.withDetail(detail)
			.with("patronRequestId", String.valueOf(patronRequestId))
			.build();
	}
}
