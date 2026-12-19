package org.olf.dcb.core.clustering;

import static services.k_int.utils.TupleUtils.curry;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.DoubleStream;

import org.apache.commons.codec.language.DoubleMetaphone;
import org.olf.dcb.core.HostLmsService;
import org.olf.dcb.core.audit.ProcessAuditService;
import org.olf.dcb.core.clustering.matching.MatchpointService;
import org.olf.dcb.core.clustering.model.ClusterRecord;
import org.olf.dcb.core.clustering.model.MatchPoint;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.core.svc.BibRecordService;
import org.olf.dcb.dataimport.job.SourceRecordService;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.dataimport.job.model.SourceRecord.ProcessingStatus;
import org.olf.dcb.indexing.SharedIndexService;
import org.olf.dcb.ingest.IngestService;
import org.olf.dcb.ingest.conversion.SourceToIngestRecordConverter;
import org.olf.dcb.storage.ClusterRecordRepository;
import org.olf.dcb.storage.MatchPointRepository;
import org.olf.dcb.storage.PatronRequestRepository;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import info.debatty.java.stringsimilarity.JaroWinkler;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.env.Environment;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.util.StringUtils;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.retry.annotation.Retryable;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.annotation.Transactional;
import io.micronaut.transaction.reactive.ReactiveTransactionStatus;
import jakarta.inject.Singleton;
import jakarta.validation.constraints.NotNull;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.function.TupleUtils;
import reactor.util.function.Tuple2;
import reactor.util.function.Tuples;
import services.k_int.events.ReactiveTransactionalBehaviours;

@Singleton
//@FeatureFlag(ImprovedRecordClusteringService.FEATURE_IMPROVED_CLUSTERING)
//@Replaces(DefaultRecordClusteringService.class)
public class DefaultRecordClusteringService implements RecordClusteringService {

	private static enum MatchConfidence {
		HIGH,
		LOW
	}

	private enum MatchTrigger {
		INGEST,
		RECLUSTER
	}

//	public static final String FEATURE_IMPROVED_CLUSTERING = "improved-clustering";

	private static final Logger log = LoggerFactory.getLogger(DefaultRecordClusteringService.class);

	private static final double COMPARISON_THRESHOLD = 0.9;
	private static final int MATCH_PAGE_SIZE = 500;
	private static final int COMPARISON_BATCH_SIZE = 200;

	private final ClusterRecordRepository clusterRecords;
	private final PatronRequestRepository patronRequests;
	private final Optional<SourceRecordService> sourceRecordService;
	private final BeanProvider<HostLmsService> hostLmsService;
	private final BeanProvider<SharedIndexService> sharedIndexService;
	private final BibRecordService bibRecords;
	private final MatchpointService matchpointService;
	private final ReactiveTransactionalBehaviours transactionalBehaviours;
	private final ProcessAuditService processAuditService;
	private final BeanProvider<ClusterHousekeepingService> housekeepingProvider; 
	private final DistributionSummary ingestMatchPageRows;
	private final DistributionSummary reclusterMatchPageRows;
	private final Counter sourceRecordsFlagged;

	public DefaultRecordClusteringService(
			ClusterRecordRepository clusterRecordRepository,
			PatronRequestRepository patronRequests,
			BibRecordService bibRecordService,
			Environment environment,
			MatchPointRepository matchPointRepository,
			Optional<SourceRecordService> sourceRecordService,
			BeanProvider<SharedIndexService> sharedIndexService, MatchpointService matchpointservice, ReactiveTransactionalBehaviours transactionalBehaviours, ProcessAuditService genericAuditService, BeanProvider<ClusterHousekeepingService> housekeepingProvider,
			BeanProvider<HostLmsService> hostLmsService, MeterRegistry meterRegistry) {
		this.clusterRecords = clusterRecordRepository;
		this.patronRequests = patronRequests;
		this.sourceRecordService = sourceRecordService;
		this.hostLmsService = hostLmsService;
		this.sharedIndexService = sharedIndexService;
		this.bibRecords = bibRecordService;
		this.matchpointService = matchpointservice;
		this.transactionalBehaviours = transactionalBehaviours;
		this.processAuditService = genericAuditService;
		this.housekeepingProvider = housekeepingProvider;
		this.ingestMatchPageRows = meterRegistry.summary("dcb.clustering.match.page.rows", "trigger", "ingest");
		this.reclusterMatchPageRows = meterRegistry.summary("dcb.clustering.match.page.rows", "trigger", "recluster");
		this.sourceRecordsFlagged = meterRegistry.counter("dcb.clustering.source.records.flagged");

		log.info("***** Using Improved Clustering Service *****");
	}

	private record ClusterMatch(ClusterRecord cluster, int votes) {
		ClusterMatch combine(ClusterMatch other) {
			return new ClusterMatch(cluster, votes + other.votes);
		}
	}

	private static Comparator<ClusterMatch> clusterCompare(Optional<ClusterRecord> currentCluster) {
		return (cluster1, cluster2) -> {
			int comp = Integer.compare(cluster2.votes(), cluster1.votes());
			if (comp == 0 && currentCluster.isPresent()) {
				comp = Boolean.compare(cluster2.cluster().equals(currentCluster.get()), cluster1.cluster().equals(currentCluster.get()));
				if (comp != 0) {
					log.trace("Current cluster used as equal weight tie-breaker.");
				}
			}

			return comp;
		};
	}

	// Get cluster record by id
	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<ClusterRecord> findById(UUID id) {
		return Mono.from(clusterRecords.findById(id));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<ClusterRecord> softDelete(ClusterRecord theRecord) {
		log.debug("Soft delete {}", theRecord.getId());
		return Mono.justOrEmpty(theRecord)
				.filter(cr -> Objects.nonNull(cr.getId()))
				// Create a new record for the deleted item.
				// Copy the selected bib to older requests that lack it before the new record clears it.
				// If an earlier retirement already cleared the selected bib, there is nothing to copy.
				.flatMap(current -> Mono.justOrEmpty(current.getSelectedBib())
					.flatMap(bibId -> Mono.from(patronRequests.captureClusterBib(current.getId(), bibId)))
					.then(Mono.fromSupplier(() -> ClusterRecord.builder()
						.id(current.getId())
						.dateCreated(current.getDateCreated())
						.isDeleted(true)
						.build()))
					.flatMap(deleted -> this.saveOrUpdate(deleted).thenReturn(deleted))
					.doOnNext(cr -> log.debug("Soft deleted cluster {}", cr.getId())));
	}

	final Map<ReactiveTransactionStatus<?>, ConcurrentLinkedQueue<Runnable>> events = new ConcurrentHashMap<>();

	final Map<ReactiveTransactionStatus<?>, Mono<Void>> trxWatchers = new ConcurrentHashMap<>();

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Void> softDeleteByIdInList(Collection<UUID> ids) {
		// A large merge can exhaust the connection's request queue if retirements race the read.
		return findAllByIdInList(ids)
			.collectList()
			.flatMapMany(Flux::fromIterable)
			.concatMap(this::softDelete)
			.then();
	}

	@Override
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public Mono<Integer> softDeleteEmptyClusterBatch(int batchSize) {
		return Flux.from(clusterRecords.findEmptyClustersForUpdate(batchSize))
			.collectList()
			.flatMap(clusters -> Flux.fromIterable(clusters)
				.concatMap(cluster -> bibRecords.findAllByContributesTo(cluster).hasElements()
					// A bib may have joined before the cluster row was locked.
					.flatMap(hasBibs -> hasBibs ? Mono.empty() : softDelete(cluster)))
				.then(Mono.just(clusters.size())));
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Flux<ClusterRecord> findAllByIdInList(Collection<UUID> ids) {
		return Flux.from(clusterRecords.findAllByIdInList(ids));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Page<UUID>> findNextPageUpdatedBefore(@NonNull Instant before, Pageable page) {
		return Mono.from(clusterRecords.findIdByDateUpdatedLessThanEqualsOrderByDateUpdated(before, page));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Page<UUID>> findNextPageIndexedBefore(@NonNull Instant before, Pageable page) {
		return Mono.from(clusterRecords.findIdByLastIndexedIsNullOrLastIndexedLessThanOrderByDateUpdated(before, page));
	}
	
	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Long> updateLastIndexed(@NonNull Collection<UUID> ids, @NonNull Instant before) {
		return Mono.from(clusterRecords.updateLastIndexed(ids, before));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Flux<ClusterRecord> findAllByIdInListWithBibs(Collection<UUID> ids) {
		return Flux.from(clusterRecords.findByIdInListWithBibs(ids));
	}

	// Move the bibs and retire their former clusters in the caller's transaction.
	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<ClusterRecord> mergeClusterRecords(ClusterRecord to, Collection<ClusterRecord> from) {

		return Mono.fromDirect(bibRecords.moveBetweenClusterRecords(from, to))
			.flatMap(cr -> softDeleteByIdInList(
				from
					.stream()
					.map(ClusterRecord::getId)
					.toList())
				.thenReturn(cr));
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<ClusterRecord> reduceClusterRecords(Map<String, ClusterMatch> matchedClusters,
			Optional<ClusterRecord> currentCluster) {

		final var comp = clusterCompare(currentCluster);

		return Mono.just(matchedClusters)
			.map(occurrences -> {

				if ((log.isDebugEnabled() && occurrences.size() > 1) || log.isTraceEnabled()) {
					occurrences.forEach(
							(id, match) -> log.debug("Matched Cluster [{}], on [{}] match points", id, match.votes()));
				}

				// Order the matched clusters with the highest vote count first.
				final List<ClusterRecord> sortedOccurrences = occurrences.values().stream()
						.sorted(comp)
						.map(ClusterMatch::cluster)
						.collect(Collectors.toList());

				// The list contains the sorted (weighted) matches via the match points. We should
				// add the current cluster as the lowest weighted cluster, if it wasn't matched by
				// the points.
				// This is likely because the previously seen bib was not matched, because the data
				// had changed so much. If we don't add this cluster, it would be left orphaned in
				// the database in certain circumstances.
				currentCluster
						.filter(current -> !occurrences.containsKey(current.getId().toString()))
						.ifPresent(sortedOccurrences::add);

				return sortedOccurrences;
			})
			.flatMap(prioritisedClusters -> {

				if (prioritisedClusters.size() == 0) {
					log.trace("Didn't match any clusters in the database and no current cluster. Requires new.");
					return Mono.empty();
				}

				// First item is our cluster match
				var primary = prioritisedClusters.remove(0);
				if (prioritisedClusters.size() == 0) {

					if (log.isTraceEnabled() && currentCluster.isPresent()) {
						log.trace("Matched [{}], which is the current cluster");
					} else {
						log.trace("Matched [{}]", primary.getId());
					}

					return Mono.just(primary)
						.flatMap(processAuditService.withAuditMessage("Matched single cluster [%s]"
							.formatted(primary.getId())));
				}

				if (log.isDebugEnabled()) {
					log.debug("Matched [{}], and need to absorb [{}]", primary.getId(), prioritisedClusters.stream()
							.map(cr -> cr.getId().toString()).collect(Collectors.joining(" ,")));
				}
				
				return processAuditService.auditMessage("Matched cluster [%s] (merging with [%d] other clusters)".formatted(primary.getId(), prioritisedClusters.size()))
					.then(mergeClusterRecords(primary, prioritisedClusters));

			});
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<ClusterRecord> doSaveOrUpdate( final ClusterRecord cluster, boolean isUpdate ) {
		final Function<ClusterRecord, Publisher<? extends ClusterRecord>> saveMethod = isUpdate
				? clusterRecords::update
				: clusterRecords::save;

		final Mono<ClusterRecord> saveChain = Mono.just(cluster)
				.map(saveMethod)
				.flatMap(Mono::from);

		if (!sharedIndexService.isPresent()) {
			return saveChain;
		}

		return saveChain
			.transform(transactionalBehaviours.doOnCommittal(c -> {
				final UUID id = c.getId();

				if (Boolean.TRUE.equals(c.getIsDeleted())) {
					log.debug("Delete index for record [{}]", id);
					sharedIndexService.get().delete(c.getId());
					return;
				}

				if (isUpdate) {
					log.debug("Update index for record [{}]", id);
					sharedIndexService.get().update(id);
					return;
				}

				// Addition
				log.debug("Add index for record [{}]", id);
				sharedIndexService.get().add(c.getId());
			}));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<ClusterRecord> saveOrUpdate(final ClusterRecord cluster) {

		return Mono.just(cluster)
			.zipWhen(cr -> Mono.from(clusterRecords.existsById(cr.getId())))
			.flatMap(TupleUtils.function(this::doSaveOrUpdate));
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<Tuple2<BibRecord, ClusterRecord>> updateBibAndClusterData(BibRecord bib,
			Collection<MatchPoint> currentMatchPoints, ClusterRecord cluster) {

		// Save the cluster
		return Mono.just(cluster)
			.flatMap(this::saveOrUpdate)
			// Update the contribution and save the bib
			.zipWhen(cr -> Mono.just(bib.setContributesTo(cr))
				.flatMap(bibRecords::saveOrUpdate))
			// We can do some things at the same time.
			.flatMap(TupleUtils.function((cr, br) ->
				// Reconcile the matchpoints and elect the primary bib on the matched cluster
				Mono.zip(matchpointService.reconcileMatchPoints(currentMatchPoints, br), electSelectedBib(cr))
						.thenReturn(Tuples.of(br, cr))));
	}

	private ClusterRecord newClusterRecord(BibRecord bib) {
		return ClusterRecord.builder()
			.id(UUID.randomUUID())
			.title(bib.getTitle())
			.selectedBib(bib.getId())
			.build();
	}
	
//	private final Queue<String> priorityReprocessingQueue = new ConcurrentLinkedQueue<>();
	
	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<Tuple2<Map<String, ClusterMatch>, Optional<ClusterRecord>>> filterOutdatedClustersAndReprocess(
			Map<String, ClusterMatch> potentialMatches, Optional<ClusterRecord> currentCluster) {

		// Read each batch of outdated cluster IDs before inserting audit rows on the same connection.
		return Flux.fromIterable(potentialMatches.values())
			.map(match -> match.cluster().getId())
			.buffer(MATCH_PAGE_SIZE)
			.concatMap(ids -> processAuditService.auditQueryResults(
				clusterRecords.getClusterIdsWithBibsPriorToVersionInList(IngestService.getProcessVersion(), ids),
				id -> "Cluster [%s] contains outdated bibs, flag for reprocessing and ignore match at this time".formatted(id)), 0)
			.concatMapIterable(Function.identity())
			.transformDeferred(transactionalBehaviours.doOnCommittal(cluster -> {
				if (currentCluster.isPresent() && cluster.equals(currentCluster.get().getId())) return;
				housekeepingProvider.get().prioritiseReprocessing(cluster.toString());
			}))
			.collect(Collectors.toSet())
			.map(excluded -> {
				excluded.forEach(id -> potentialMatches.remove(id.toString()));
				return Tuples.of(potentialMatches, currentCluster);
			});
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<Tuple2<BibRecord, ClusterRecord>> clusterUsingMatchPoints(BibRecord bib,
			Collection<MatchPoint> matchPoints) {
		return matchClusters(bib, matchPoints)
			// Map each cluster ID to its record and vote count. A set would give every cluster
			// equal weight, while a list would retain a copy of the cluster for every matching bib.
			.collect(Collectors.toMap(cluster -> cluster.getId().toString(),
				cluster -> new ClusterMatch(cluster, 1), ClusterMatch::combine))
			.zipWith(bibRecords.getClusterRecordForBib(bib.getId()).singleOptional())
			// Check to see if we want to reprocess any of these cluster records.
			// We need to if they contain any bibs not on the latest processing version.
			
			// Simply filter out those cluster records, allowing this bib to only match with
			// Up-to-date entries.
			.flatMap( TupleUtils.function( this::filterOutdatedClustersAndReprocess ))
			.flatMap( TupleUtils.function( this::reduceClusterRecords ))
			.switchIfEmpty(Mono.just(bib)
				.flatMap(processAuditService.withAuditMessage("No existing cluster, create a new one"))
				.map(this::newOrExistingClusterRecord))
			.flatMap( curry(bib, matchPoints, this::updateBibAndClusterData) );
	}

	private ClusterRecord newOrExistingClusterRecord(BibRecord bib) {
		if (bib.getContributesTo() != null) {
			log.warn(
					"Asked to create a new cluster record because no other clusters matched, but the record already points at a cluster");
		}
		return newClusterRecord(bib);
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<Map<String, MatchPoint>> findAllCandidateMatchPoints(BibRecord bib, Collection<UUID> pointValues) {

		// Fetch all the candidate match points.
		return matchpointService.getAllCandidateMatchpointHits(bib, pointValues)
				.collectMap(mp -> mp.getValue().toString());
	}

	private static MatchConfidence initialMatchConfidence(MatchPoint mp) {

		final String domain = mp.getDomain().toUpperCase();

		if (MatchpointService.HIGH_CERTAINTY_IDS.test(domain))
			return MatchConfidence.HIGH;

		return MatchConfidence.LOW;
	}

	private static final JaroWinkler JW = new JaroWinkler();
	private static final DoubleMetaphone DM = new DoubleMetaphone();

	@FunctionalInterface
	private static interface StringSimilarityFunction extends BiFunction<String, String, Double> {}

	private static List<StringSimilarityFunction> similarityFunctions = List.of(
			JW::distance,
			DefaultRecordClusteringService::metaphoneSimilarity);

	private static double metaphoneSimilarity(String s1, String s2) {
		// Similarity in metaphone helps us to match based on typos, without needing exact matches. 
		return DoubleStream.of(
			JW.distance(DM.doubleMetaphone(s1), DM.doubleMetaphone(s2)))
			.max()
			.orElse(0);
	}

	protected double compareBlockingTitles(BibRecord reference, BibRecord candidate) {
		
		// Compare the blocking titles.
		String refTitle = StringUtils.trimToNull( reference.getBlockingTitle() );
		String candidateTitle = StringUtils.trimToNull( candidate.getBlockingTitle() );
		
		// If either are null then return 0
		
		if (candidateTitle == null || refTitle == null) return 0;

		// Score is the average of applying all the similarity functions.
		final double score = similarityFunctions.stream()
			.mapToDouble(fun -> fun.apply(refTitle, candidateTitle))
			.average()
			.orElse(0d);
		
		if (!log.isDebugEnabled()) {
			log.debug("Comparing [{}] to [{}] yields similarity score of [{}]", refTitle, candidateTitle, score);
		}
		
		return score;
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Flux<ClusterRecord> doCompareBibs(BibRecord compareTo, Map<BibRecord, List<MatchPoint>> clusterBibs) {

		return Mono.just(clusterBibs)
			.flatMapMany(bibs -> {
//				final Set<ClusterRecord> matches = new HashSet<>();
				final Set<ClusterRecord> matches = new HashSet<>();
				final List<String> auditLog = new ArrayList<>();

				bibs.forEach((candidate, points) -> {
					
					if (candidate.getContributesTo() == null)
						return;
					
					if (matches.contains(candidate.getContributesTo()))
						return;


					boolean hasTitleMatch = false;
					boolean hasNoneTitleMatch = false;

					for (var mp : points) {
						// Match points are exact matches only. We'll deal with these first. Exact
						// title-type matches still
						// require other matches to be considered.
						if (mp.getDomain().toUpperCase().endsWith("TITLE")) {
							// Matched a title of some kind.
							hasTitleMatch = true;

						} else {
							hasNoneTitleMatch = true;
						}

						// If we have a title and none title match we can leave early.
						if (hasTitleMatch && hasNoneTitleMatch)
							break; // Exit if we've learned enough.
					}

					// If we have a none title match but no title match... We can compare by reading
					// in the candidate data
					if (hasNoneTitleMatch) {
						auditLog.add("One or more low confidence matches with bib [%s], check title-type properties...".formatted(candidate.getId()));
						
						if (hasTitleMatch) {
							// Add the cluster record as a match and return.
							auditLog.add("Exact match on at least one title-type property with bib [%s]. Match!".formatted(candidate.getId()));
							
							matches.add(candidate.getContributesTo());

						} else {
							// Need do to a data comparison of the title-types.
							log.info(
								"Potential match between [{}] and [{}] required deeper examination",
								compareTo.getId(), candidate.getId());
							
							double matchScore = compareBlockingTitles(compareTo, candidate);
							if (matchScore >= COMPARISON_THRESHOLD) {
								var cluster = candidate.getContributesTo();
								if (log.isDebugEnabled()) {
									log.debug(
											"Potential bib match of [{}] with [{}] scored [{}]. Match cluster [{}]",
											compareTo.getId(), candidate.getId(), matchScore,
											cluster.getId());
								}
								auditLog.add("Blocking title similarity [%#.2f%%] with bib [%s] greater or equal to threashold [%#.2f%%]. Match!".formatted(
										(matchScore * 100d),	candidate.getId(), (COMPARISON_THRESHOLD * 100d) ));
								
								// Add to secondary matches
								matches.add(cluster);
							} else {
								if (log.isDebugEnabled()) {
									log.debug(
										"Potential bib match of [{}] with [{}] scored [{}] which is lower than the [{}] threshold. None-match",
										compareTo.getId(), candidate.getId(), matchScore, COMPARISON_THRESHOLD);
								}
								auditLog.add("Blocking title similarity [%#.2f%%] with bib [%s] less than threashold [%#.2f%%]. No Match".formatted(
										matchScore,	candidate.getId(), COMPARISON_THRESHOLD));
							}
						}
					}
				});

				// Emit the matches after auditing this batch of comparisons.
				return processAuditService.auditQueryResults(Flux.fromIterable(auditLog), Function.identity())
					.thenMany(Flux.fromIterable(matches));
			});
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Flux<ClusterRecord> doExtraProcessing(BibRecord compareTo, Collection<MatchPoint> candidates,
			Collection<ClusterRecord> alreadyMatchedClusters) {

		if (candidates.isEmpty()) {
			log.debug("No extra processing for bib [{}] required", compareTo.getId());

			return Flux.empty();
		}
		
		return Mono.just(candidates.stream()
			.filter( mp -> !mp.getBibId().equals(compareTo.getId()) )
			.collect(Collectors.groupingBy(MatchPoint::getBibId)))

			.flatMap(bibIdMap -> chunkLoadBibsAndCluster(bibIdMap.keySet(), COMPARISON_BATCH_SIZE)
				.filter(bib -> !alreadyMatchedClusters.contains(bib.getContributesTo()))
				.collectMap(Function.identity(), bib -> bibIdMap.get(bib.getId()), LinkedHashMap::new))
			.flatMapMany(bibsToCheck -> doCompareBibs(compareTo, bibsToCheck));
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Flux<ClusterRecord> matchClusters(BibRecord bib, Collection<MatchPoint> matchPoints) {
		log.trace("match clusters : {}", matchPoints);

		if (matchPoints.size() == 0)
			log.error("0 match points from {}", bib);

		return Flux.fromIterable(matchPoints)
			.collectMultimap( DefaultRecordClusteringService::initialMatchConfidence )
			.flatMapMany( rankedPoints -> getListOfMatchedClusters(bib, rankedPoints) );
	}

	private static final class MatchCursor {
		private MatchPoint after;
		private List<MatchPoint> pending = new ArrayList<>();

		// Points are ordered by bib ID, then point ID. Only the last bib of a full page
		// can have more evidence to come. A short (including empty) page completes it.
		private Flux<MatchPoint> completeBibs(List<MatchPoint> page) {
			after = page.size() == MATCH_PAGE_SIZE ? page.getLast() : null;
			pending.addAll(page);
			if (after != null && pending.getFirst().getBibId().equals(after.getBibId())) {
				// A single bib can span several full pages. Keep accumulating its points.
				return Flux.empty();
			}

			int end = pending.size();
			while (after != null && end > 0 && pending.get(end - 1).getBibId().equals(after.getBibId())) {
				end--;
			}
			var complete = pending.subList(0, end);
			pending = new ArrayList<>(pending.subList(end, pending.size()));
			return Flux.fromIterable(complete);
		}
	}

	private Flux<ClusterRecord> matchPages(BibRecord bib, Collection<UUID> values,
			@Nullable Function<MatchPoint, String> auditMessage,
			Function<Flux<MatchPoint>, Flux<ClusterRecord>> processPage) {
		if (values.isEmpty()) {
			return Flux.empty();
		}

		return Flux.deferContextual(context -> {
			var cursor = new MatchCursor();
			var trigger = context.getOrDefault(MatchTrigger.class, MatchTrigger.INGEST);
			var pageRows = trigger == MatchTrigger.RECLUSTER ? reclusterMatchPageRows : ingestMatchPageRows;
			// Repeat the whole page operation. Starting the next query before comparisons
			// and audit writes finish can block those writes on the same connection.
			return Flux.defer(() -> {
				// Read each page before writing its audit entries. Interleaving the two stalled at 448 rows.
				var matches = matchpointService.findMatchPage(bib, values, cursor.after, MATCH_PAGE_SIZE);
				var page = auditMessage == null ? matches.collectList()
					: processAuditService.auditQueryResults(matches, auditMessage);
				return page
					.doOnNext(rows -> pageRows.record(rows.size()))
					.flatMapMany(rows -> processPage.apply(cursor.completeBibs(rows)));
			}).repeat(() -> cursor.after != null);
		});
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Flux<ClusterRecord> getListOfMatchedClusters(BibRecord bib, Map<MatchConfidence, Collection<MatchPoint>> rankedPoints) {
		
		final Map<UUID, MatchPoint> matchPointValueMap = new HashMap<>();
		
		// Create a map of matchpoints with the value as the key so we can easily look up the matches and produce an audit log message
		rankedPoints.forEach((confidence, mps) -> {
			mps.forEach( mp -> {
				matchPointValueMap.put(mp.getValue(), mp);
			});
		});
		
		// Set of unique high-confidence values.
		final var highConfidenceValues = rankedPoints.getOrDefault(MatchConfidence.HIGH, Collections.emptySet())
			.stream()
			.map(MatchPoint::getValue)
			.collect(Collectors.toUnmodifiableSet());
		final var lowConfidenceValues = rankedPoints.getOrDefault(MatchConfidence.LOW, Collections.emptySet())
			.stream()
			.map(MatchPoint::getValue)
			.collect(Collectors.toUnmodifiableSet());
		
		var primaryMatches = matchPages(bib, highConfidenceValues, hit -> {
				// The database match point omits the source text. Look it up on the incoming bib's
				// own match point so we can explain the match without storing debug data on every point.
				var own = matchPointValueMap.get(hit.getValue());
				return "High confidence match with Bib [%s] on [%s] = [%s]".formatted(
					hit.getBibId(), own.getDomain(), own.getSourceValueHint());
			}, hits -> hits
				// Audit every hit, but give each distinct bib one vote for its cluster.
				.map(MatchPoint::getBibId)
				.distinctUntilChanged()
				.buffer(MATCH_PAGE_SIZE)
				.concatMap(clusterRecords::findClustersForBibs, 0));
		if (lowConfidenceValues.isEmpty()) {
			return primaryMatches;
		}

		return Flux.defer(() -> {
			var matchedClusters = new HashSet<ClusterRecord>();
			var secondaryMatches = matchPages(bib, lowConfidenceValues, null, hits -> hits
				// Older stored points can lack a domain. The value identifies the generated point's domain.
				.map(hit -> hit.getDomain() == null
					? hit.toBuilder().domain(matchPointValueMap.get(hit.getValue()).getDomain()).build()
					: hit)
				// Compare all the evidence for a bib together, even if it spans two pages.
				.bufferUntilChanged(MatchPoint::getBibId)
				.buffer(COMPARISON_BATCH_SIZE)
				.concatMap(groups -> doExtraProcessing(bib, groups.stream().flatMap(List::stream).toList(), matchedClusters), 0));
			return primaryMatches.concatWith(secondaryMatches).doOnNext(matchedClusters::add);
		});
	}
	
	@Transactional(propagation = Propagation.REQUIRED)
	protected Flux<BibRecord> chunkLoadBibsAndCluster( Collection<UUID> ids, int max ) {
		return Flux.fromIterable(ids)
			.buffer(max)
			.concatMap( bibRecords::findAllIncludingClusterByIdIn );
	}

	@Override
	@Transactional(propagation = Propagation.NESTED)
	public Mono<BibRecord> clusterBib(final BibRecord bib) {

		return matchpointService.generateMatchPoints(bib)
			.collectList()
			.flatMap(curry(bib, this::clusterUsingMatchPoints))
			.map(TupleUtils.function((savedBib, savedCluster) -> {
				log.trace("Cluster {} selected for bib {}", savedCluster, savedBib);
				return savedBib;
			}))
			// Set the subject for the audit messages produced upstream
			// The process ID should already be set by the job initiator.
			.transform( processAuditService.withProcessAudit(process -> process
				.processSubject(bib.getId())) );
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public <T> Mono<Page<T>> getPageAs(Optional<Instant> since, Pageable pageable, Function<ClusterRecord, T> mapper) {

		// return Mono.from( _clusterRecordRepository.findAll(pageable) )
		return Mono.from(
			clusterRecords.findByDateUpdatedGreaterThanOrderByDateUpdated(
				since.orElse(Instant.ofEpochMilli(0L)),
				pageable))

			.map(page -> page.map(mapper));
	}

	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<ClusterRecord> electSelectedBib(final ClusterRecord cr) {
		return electSelectedBib(cr, Optional.empty());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<ClusterRecord> electSelectedBib(final ClusterRecord cr, final Optional<BibRecord> ignoreBib) {
		// Use the record with the highest score
		return bibRecords.findTop2HighestScoringContributorId(cr)
			.filter(id -> ignoreBib
				.map(ignore -> !id.toString().equals(ignore.getId().toString()))
				.orElse(Boolean.TRUE))

			.next()
			.flatMap(bibRecords::getById)
			.map(contrib -> {
				log.trace("Setting selected bib on cluster record {} to {}", cr.getId(), contrib.getId());
				return cr.setSelectedBib(contrib.getId())
						.setTitle(contrib.getTitle());
			})
			.defaultIfEmpty(cr)
			.flatMap(this::saveOrUpdate);
	}
	
	@NonNull
	@Override
	public Mono<Void> reprocessBibsWithNoCluster() {
		
		return Mono.defer( this::processReachableBibs )
			.then( Mono.defer( bibRecords::tidyUnreachableBibs ) )
			.then();
	}

	@NonNull
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	protected Mono<Void> processReachableBibs() {
		return Mono.from( clusterRecords.reprocessOrphanedBibsWithSource() )
			.doOnNext(sourceRecordsFlagged::increment)
			.doOnSuccess( num -> log.info("Flagged [{}] reachable bibs with no cluster for reprocessing", num) )
			.then();
	}

	/*
	 * Original disperseAndRecluster retained for comparison.
	 *
	@Override
	@Retryable
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public Mono<UUID> disperseAndRecluster(@NotNull @NonNull UUID clusterID) {

		// Cluster record
		Mono<ClusterRecord> manifestClusterRecord = findById(clusterID).cache();

		// Cluster bibs
		Flux<BibRecord> theBibs = Mono.defer(() -> manifestClusterRecord)
			.flatMapMany(bibRecords::findAllByContributesTo)
			.concatMap( bibRecords::checkOrphanedBib )
			.cache();

		// Get the selected bib, or the first from all bibs if no selected item.
		// This will let us keep the existing cluster.
		Mono<String> findBibToPreserve = manifestClusterRecord
			.mapNotNull(ClusterRecord::getSelectedBib)
			.switchIfEmpty(theBibs
				.next()
				.map(BibRecord::getId))

			.map(Objects::toString)
			.doOnSuccess(val -> {
				if (val == null) log.warn("No primary bib for cluster [{}]", clusterID);
			});

		// Regenerate match points for all the bibs in the cluster.
//		Flux<BibRecord> refingerprintBibs = theBibs
//			.flatMap(bib -> {
//				log.debug("Regenerate matchpoints for bib [{}]", bib.getId());
//				return matchpointGenerator.generateMatchPoints(bib)
//					.collectList()
//					.flatMap(matchPoints -> matchpointGenerator.reconcileMatchPoints(matchPoints, bib))
//					.thenReturn(bib);
//			});
		
		
		// First thing to do is to delete all orphaned bibs from the cluster

		return findBibToPreserve
			// No bibs attached to this cluster, ensure soft deleted
			.switchIfEmpty(manifestClusterRecord
				.flatMap(this::softDelete)
				.then(Mono.empty()))
			
			// Cluster has at least one bib, refingerprint all bibs.
			.flatMapMany(primaryBib -> theBibs
				.map(currentBib -> {
					
					// Leave primary bib owner unchanged.
					if (currentBib.getId().toString().equals(primaryBib)) {
						log.debug("Leave cluster contribution for bib [{}], as it's the primary contibutor", currentBib.getId());
						return currentBib; 
					}
					
					log.debug("Null out cluster contribution for bib [{}]", currentBib.getId());
					return currentBib.setContributesTo(null);
				})
				.distinct(br -> br.getId().toString())
				.flatMap(currentBib -> {
					log.debug("Saving bib [{}]", currentBib.getId());
					return bibRecords.saveOrUpdate(currentBib);
				})
				.sort((br1, br2) -> br1.getContributesTo() != null ? 1 : 0)
				.concatMap(bib -> {
					// Because of the use of LIKE in this query (because of the strangely loose
					// identifiers),
					// we shouldn't assume 1 record. Here it's fairly safe to schedule all matches
					// for "reprocessing"
					if (!log.isWarnEnabled()) {

						return bibRecords.findSourceRecordForBib(bib);
					}

					// Output a warning if we matched more than one source for a bib.
					return bibRecords.findSourceRecordForBib(bib)
						.collectList()
						.map(hits -> {
							if (hits.size() != 1) {
								log.warn("Couldn't find single source record for bib [{}], found {} matches",
									bib.getId(), hits.size());
							}

							return hits;
						})
						.flatMapMany(Flux::fromIterable);
				})

				.map(SourceRecord::getId)
				.flatMap(sourceId -> Mono.justOrEmpty(sourceRecordService)
					.flatMap(sourceRecords -> {
						log.debug("Flag sourceRecord [{}] for reprocessing", sourceId);
						return sourceRecords.requireProcessing(sourceId);
					})))
			.then(Mono.fromSupplier(() -> {
				sharedIndexService.get().update(clusterID);
					return clusterID;
				}));
	}
	*/

	@Override
	@Retryable
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public Mono<UUID> disperseAndRecluster(@NotNull @NonNull UUID clusterID) {
		return findById(clusterID)
			.flatMap(cluster -> bibRecords.findAllByContributesTo(cluster)
				.concatMap(bibRecords::checkOrphanedBib)
				.distinct(BibRecord::getId)
				.collectList()
				.flatMap(bibs -> {
					if (bibs.isEmpty()) {
						return softDelete(cluster).then();
					}

					var primary = bibs.stream()
						.filter(bib -> bib.getId().equals(cluster.getSelectedBib()))
						.findFirst()
						.orElseGet(() -> bibs.getFirst());
					var detached = bibs.stream()
						.filter(bib -> !bib.getId().equals(primary.getId()))
						.toList();

					return Flux.fromIterable(detached)
						.flatMap(bib -> bibRecords.saveOrUpdate(bib.setContributesTo(null)))
						.then(Mono.defer(() -> refreshPrimaryAndQueueBibs(primary, detached, bibs)));
				}))
			.then(Mono.fromSupplier(() -> {
				sharedIndexService.ifPresent(index -> index.update(clusterID));
				return clusterID;
			}));
	}

	private Mono<Void> refreshPrimaryAndQueueBibs(BibRecord primary, List<BibRecord> detached, List<BibRecord> allBibs) {
		if (sourceRecordService.isEmpty()) {
			return Mono.empty();
		}

		var processVersion = primary.getProcessVersion();
		if (detached.isEmpty() || (processVersion != null && processVersion >= IngestService.getProcessVersion())) {
			return queueBibsForReprocessing(allBibs);
		}

		// Publish the sibling flags in the same transaction as the refreshed primary.
		return bibRecords.findSourceRecordForBib(primary)
			.single()
			.flatMap(source -> refreshPrimaryBib(primary.getId(), source))
			.then(Mono.defer(() -> queueBibsForReprocessing(detached)));
	}

	private Mono<Void> refreshPrimaryBib(UUID bibId, SourceRecord source) {
		var sourceRecords = sourceRecordService.orElseThrow();
		var hosts = hostLmsService.get();
		return hosts.findById(source.getHostLmsId())
			.flatMap(hosts::getIngestSourceFor)
			.ofType(SourceToIngestRecordConverter.class)
			.publishOn(Schedulers.boundedElastic())
			.flatMap(converter -> converter.convertSourceToIngestRecord(source))
			.filter(record -> bibId.equals(record.getUuid()))
			.switchIfEmpty(Mono.error(() -> new IllegalStateException(
				"Source record %s did not convert to retained bib %s".formatted(source.getId(), bibId))))
			.flatMap(bibRecords::process)
			.flatMap(bib -> clusterBib(bib)
				.contextWrite(context -> context.put(MatchTrigger.class, MatchTrigger.RECLUSTER))
				.switchIfEmpty(Mono.error(() -> new IllegalStateException(
					"Clustering returned no result for retained bib " + bibId))))
			.then(Mono.defer(() -> sourceRecords.updateProcessingInformation(
				source.getId(), Instant.now(), ProcessingStatus.SUCCESS,
				"Bib [%s] reprocessed during cluster dispersion".formatted(bibId))))
			.transform(ProcessAuditService.withNewProcessAudit("ingest"));
	}

	private Mono<Void> queueBibsForReprocessing(List<BibRecord> bibs) {
		var sourceRecords = sourceRecordService.orElseThrow();
		return Flux.fromIterable(bibs)
			.concatMap(bibRecords::findSourceRecordForBib)
			.map(SourceRecord::getId)
			.distinct()
			.flatMap(sourceRecords::requireProcessing)
			.doOnNext(sourceRecordsFlagged::increment)
			.then();
	}

	@Override
	public Flux<MatchPoint> generateMatchPoints(BibRecord bibRecord) {
		return matchpointService.generateMatchPoints(bibRecord);
	}
}
