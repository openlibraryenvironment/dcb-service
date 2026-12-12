package org.olf.dcb.core.svc;

import static org.olf.dcb.utils.DCBStringUtilities.generateBlockingString;
import static org.olf.dcb.utils.DCBStringUtilities.uuid5ForIdentifier;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

import org.olf.dcb.core.clustering.RecordClusteringService;
import org.olf.dcb.core.clustering.RecordClusteringService.MissingAvailabilityInfo;
import org.olf.dcb.core.clustering.model.ClusterRecord;
import org.olf.dcb.core.model.BibIdentifier;
import org.olf.dcb.core.model.BibRecord;
import org.olf.dcb.dataimport.job.SourceRecordService;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.ingest.IngestService;
import org.olf.dcb.ingest.job.IngestJob;
import org.olf.dcb.ingest.model.Identifier;
import org.olf.dcb.ingest.model.IngestRecord;
import org.olf.dcb.metrics.MetricService;
import org.olf.dcb.metrics.MetricStatus;
import org.olf.dcb.metrics.MetricTags;
import org.olf.dcb.processing.ProcessingStep;
import org.olf.dcb.storage.BibIdentifierRepository;
import org.olf.dcb.storage.BibRepository;
import org.olf.dcb.storage.MatchPointRepository;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import io.micronaut.context.BeanProvider;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.util.StringUtils;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.transaction.TransactionDefinition.Propagation;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.function.TupleUtils;


@Singleton
public class BibRecordService {

	private static final Logger log = LoggerFactory.getLogger(BibRecordService.class);

	private final BibRepository bibRepo;

	private final BibIdentifierRepository bibIdentifierRepo;
	private final BeanProvider<RecordClusteringService> recordClusteringServiceProvider;

	private final BeanProvider<SourceRecordService> sourceRecords;
	
	private final MetricService metricsService;

	private final MatchPointRepository matchPointRepository;
	private final BeanProvider<IngestJob> ingest;


	public BibRecordService(
	  BibRepository bibRepo,
	  BibIdentifierRepository bibIdentifierRepository,
	  MetricService metricsService, BeanProvider<RecordClusteringService> recordClusteringServiceProvider, MatchPointRepository matchPointRepository, BeanProvider<SourceRecordService> sourceRecordService, BeanProvider<IngestJob> ingest) {
		this.bibRepo = bibRepo;
		this.bibIdentifierRepo = bibIdentifierRepository;
		this.recordClusteringServiceProvider = recordClusteringServiceProvider;
		this.sourceRecords = sourceRecordService;
		this.metricsService = metricsService;
		this.matchPointRepository = matchPointRepository;
		this.ingest = ingest;
	}

	private BibRecord step1(final BibRecord bib, final IngestRecord imported) {
		// log.info("Executing step 1");

		bib.setProcessVersion(IngestService.getProcessVersion());

    // We need to pull forward any important changed properties from the ingest record here
    // Once created, fields will not be automatically updated when records are reprocessed unless
    // we manually set them here - title, canonical metadata, etc. It would be nice to avoid
    // updates unless really necessary
    bib.setCanonicalMetadata(imported.getCanonicalMetadata());
    bib.setTitle(imported.getTitle());

		return bib;
	}

	private BibRecord minimalRecord(final IngestRecord imported) {

		return BibRecord.builder()
				.id(imported.getUuid())
				.title(imported.getTitle())
				.sourceSystemId(imported.getSourceSystem().getId())
				.sourceRecordId(imported.getSourceRecordId())
				.recordStatus(imported.getRecordStatus())
				.typeOfRecord(imported.getTypeOfRecord())
				.derivedType(imported.getDerivedType())
				.blockingTitle(generateBlockingString(imported.getTitle()))
				.canonicalMetadata(imported.getCanonicalMetadata())
        .metadataScore(imported.getMetadataScore())
        .sourceRecordUuid(imported.getSourceRecordUuid())
        .build();
	}

	@Transactional
	public Mono<BibRecord> update(final BibRecord record) {
		return Mono.from(bibRepo.update(record));
	}

	@Transactional
	public Mono<BibRecord> saveOrUpdate(final BibRecord record) {
		return Mono.from(bibRepo.existsById(record.getId()))
			.map(exists -> exists ? bibRepo.update(record) : bibRepo.save(record))
			.flatMap(Mono::from);
	}
	
	@Transactional
	public Mono<BibRecord> getById(final UUID id) {
		return Mono.just(id)
			.map(bibRepo::getById)
			.flatMap(Mono::from);
	}

	// https://github.com/micronaut-projects/micronaut-data/discussions/1405
	@Transactional
	public Mono<BibRecord> getOrSeed(final IngestRecord source) {
		return Mono.fromDirect(bibRepo.findById(source.getUuid()))
      .map( r -> {
        // Here we can apply any changes to the source record schema - for example adding the source record UUID
        if ( ( r != null ) && ( r.getSourceRecordUuid() == null ) ) {
          r.setSourceRecordUuid(source.getSourceRecordUuid());
        }
        return r;
      })
			.defaultIfEmpty(minimalRecord(source));
	}

	public Flux<BibRecord> findAllByContributesTo(final ClusterRecord clusterRecord) {
		return Flux.from(bibRepo.findAllByContributesTo(clusterRecord));
	}
	
	public Flux<BibRecord> findAllByContributesToInList(final Collection<ClusterRecord> contributesTo) {
		return Flux.from(bibRepo.findAllByContributesToInList(contributesTo));
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<ClusterRecord> getClusterRecordForBib(UUID bibId) {
		return Mono.from(bibRepo.findContributesToById(bibId));
	}

	public Flux<BibIdentifier> findAllIdentifiersForBib(BibRecord owner) {
		return Flux.from(bibIdentifierRepo.findAllByOwner(owner));
	}

	@Transactional
	protected Mono<BibRecord> saveIdentifiers(BibRecord savedBib, IngestRecord source) {
    // log.info("Saving identifiers for {}",savedBib != null ? savedBib.getId() : "null" );
		return Flux.fromIterable(source.getIdentifiers())
				.map(id -> ingestRecordIdentifierToModel(id, savedBib))
        .distinct()
        // .doOnNext(id -> log.info("processing identifier {} {} {}",id.getValue(),id.getNamespace(),id.getConfidence()))
				.flatMap(this::saveOrUpdateIdentifier)
        .map(BibIdentifier::getId)
        .collectList()
        .flatMap( savedIdList -> purgeDeletedIdentifiers(savedBib,savedIdList));
	}

	@SuppressWarnings("unused")
	@Transactional
	protected Mono<BibRecord> purgeDeletedIdentifiers(BibRecord savedBib, List<UUID> validIdentifierIdList) {
    return Mono.from(bibIdentifierRepo.deleteAllByOwnerIdAndIdNotIn(savedBib.getId(), validIdentifierIdList))
      .doOnNext( del -> {
        // if (del > 0) 
        //   log.info("Purged {} existing identifiers that are no longer valid from {}", del, savedBib.getId());
        // else
        //   log.info("No removals for {}", savedBib.getId());
      })
			.then(Mono.just(savedBib));
  }

	@SuppressWarnings("unused")
	@Transactional
	protected Mono<BibIdentifier> saveOrUpdateIdentifier(BibIdentifier bibIdentifier) {
	  // log.debug("saveOrupdateIdentifier {} {} {} hc={}",bibIdentifier.getNamespace()+":"+bibIdentifier.getValue(),bibIdentifier.getId(),bibIdentifier.hashCode());
		return Mono.from(bibIdentifierRepo.existsById(bibIdentifier.getId()))
      .flatMap(exists -> Mono
				.fromDirect(exists ? 
          updateIdentifier(bibIdentifier) : 
          saveIdentifier(bibIdentifier)))
        .doOnError( e -> log.error("Problem saving identifier "+bibIdentifier.getNamespace()+":"+bibIdentifier.getValue()+" "+bibIdentifier.getConfidence()+" "+bibIdentifier.hashCode()));
	}

  private Publisher<? extends BibIdentifier> saveIdentifier(BibIdentifier bibIdentifier) {
    return bibIdentifierRepo.save(bibIdentifier);
  }

  private Publisher<? extends BibIdentifier> updateIdentifier(BibIdentifier bibIdentifier) {
    return bibIdentifierRepo.update(bibIdentifier);
  }

	private BibIdentifier ingestRecordIdentifierToModel(Identifier id, BibRecord owner) {

		return BibIdentifier
      .builder()
      .id(uuid5ForIdentifier(id.getNamespace(), id.getValue(), owner.getId()))
      .owner(owner)
			.value(id.getValue() != null ? id.getValue().substring(0, Math.min(id.getValue().length(), 254)) : null)
			.namespace(id.getNamespace() != null ? id.getNamespace().substring(0, Math.min(id.getNamespace().length(), 254))	: null)
			.confidence(id.getConfidence())
			.build();
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<ClusterRecord> moveBetweenClusterRecords(Collection<ClusterRecord> fromAll, ClusterRecord to) {
		return Mono.fromDirect(bibRepo.updateByContributesToInList(fromAll, to)).thenReturn(to);
	}
	
	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<Long> deleteBibIdentifers( BibRecord bib ) {
		
		return Mono.from( bibIdentifierRepo.deleteAllByOwner(bib) );
	}
	
	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<Long> deleteBibMatchPoints( BibRecord bib ) {
		
		return Mono.from( matchPointRepository.deleteAllByBibId(bib.getId()) );
	}
	
	@Transactional(propagation = Propagation.MANDATORY)
	protected Mono<BibRecord> deleteRelatedItems( @NonNull final BibRecord bib ) {
		
		return Mono.zip( deleteBibIdentifers( bib ), deleteBibMatchPoints( bib ) )
			.map(TupleUtils.function( ( idCount, matchPointCount ) -> {
				// log.debug("Removed {} identifiers and {} match-points for bib", idCount, matchPointCount );
				return idCount + matchPointCount;
			}))
			.thenReturn(bib);
	}
	
	@Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
	protected Mono<List<BibRecord>> getPageOfUnreachableBibs() {
		return Flux.from( bibRepo.findTop1000ByContributesToIsNullAndSourceRecordUuidIsNull() )
			.collectList()
			.filter(Predicate.not( List::isEmpty ));
	}
	
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	protected Mono<Long> tidyPageOfBibs(List<BibRecord> bibs) {
		final long initialSize = bibs.size();
		return Flux.fromIterable( bibs )
			
			.concatMap( this::checkOrphanedBib )
			.count()
			// The number deleted is the difference between the count of reachable
			// bibs and the original list size
			.map( reachable -> (initialSize - reachable));
	}
	
	@SuppressWarnings("unused")
	public Mono<Long> tidyUnreachableBibs() {
		return Mono.defer( this::getPageOfUnreachableBibs )
			.expand( _records -> getPageOfUnreachableBibs() )
			.concatMap( this::tidyPageOfBibs )
			.reduce( Long::sum )
			.doOnSuccess( total -> log.info( "Tidied [{}] unreachable bibs (No cluster or source)", Optional.ofNullable( total ).orElse(0L)));
	}
	
	/**
	 * Check for bib without source record. 
	 * @param bib
	 * @return
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<BibRecord> checkOrphanedBib(@NonNull BibRecord bib) {
		// Delete if there is no source record for the bib.
		// Either returns the updated bib or an empty bib if deleted.
		
		// Check delete first.
		return findSourceRecordForBib(bib)
			.collectList()
			.flatMap( matchedSources -> {
				
				// If we match multiple sources... We should assume that they
				// will be flagged for reprocessing and treat the bib as if we got a single source for now.
				if (matchedSources.size() > 0) {
					
					// Matched 1 source only.
					// if the bib has no uuid column then fix it here.
					if (matchedSources.size() == 1 && bib.getSourceRecordUuid() == null) {
						// Set the uuid source column, and save, return altered bib.
						
						return Mono.just( matchedSources.get(0).getId() )
							.map( bib::setSourceRecordUuid )
							.flatMap( this::saveOrUpdate );
					}
					
					// Just return the original bib as none-orphaned.
					return Mono.just(bib);
				}
				
				// No source record could be determined. Delete the bib and cause the cluster to update.
				return deleteBibAndUpdateCluster(bib)
					.doOnNext( toDelete -> log.info( "Deleting bib [{}] with no source record (Orphaned)", toDelete))
					// Return empty mono.
					.then(Mono.empty());
			});
	}
	
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<BibRecord> deleteBibAndUpdateCluster(@NonNull BibRecord bib) {
		return Mono.justOrEmpty( bib.getId() )
			.flatMap( this::getClusterRecordForBib )
			.flatMap( cr -> findAllByContributesTo(cr)
				.count()
				.flatMap( size -> size > 1 ? recordClusteringServiceProvider.get()
						.electSelectedBib(cr, Optional.ofNullable(bib))
						.then(Mono.<ClusterRecord>empty()) : Mono.just( cr ) )
			)
			// .doOnNext( cr -> log.debug("Soft deleteing cluster record {} as single referenced bib to be deleted.", cr.getId()) )
			.flatMap( recordClusteringServiceProvider.get()::softDelete )
			.then( Mono.defer(() -> {
				log.info("Deleteing bib [{}]", bib.getId());
				return deleteBibAndRelations(bib)
          .doOnError(err -> log.error("Problem in delete bib",err) )
          .thenReturn(bib); 
			}));
	}
	
	@Transactional
	protected Mono<Void> deleteBibAndRelations(@NonNull BibRecord bib) {
		return deleteRelatedItems( bib )
      .doOnNext(b -> log.info("Deleted related records {}",b.getId() ) )
			.map(BibRecord::getId)
      .doOnNext(bi -> log.info("Calling bib repo delete with {}",bi))
			.map(bibRepo::delete)
			.flatMap(Mono::from);
	}
	
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<BibRecord> deleteAssociatedBib (final IngestRecord source) {
		return getOrSeed(source)
      .doOnNext(r -> log.info("Got source for deletion {}",r.getId()))
			.flatMap(this::deleteBibAndUpdateCluster);
	}
	
	private Mono<SourceRecord> emitReachableBibFromSource(UUID bibId, SourceRecord sr) {
		// Assumes that bib id is equal to ingest ID which it is at the time of writing.
		return ingest.get().tryConvertToIngestRecord(sr)
			.map(IngestRecord::getUuid)
			.flatMap( irId -> bibId.toString().equalsIgnoreCase( irId.toString() ) ? Mono.just(sr) : Mono.empty());
	}
	
	@Transactional(propagation = Propagation.MANDATORY)
	public @NonNull	Flux<SourceRecord> findSourceRecordForBib(@NonNull BibRecord bibRecord) {
		
		// Shortcut the method to not do the like query.
		final UUID sourceRecordLocalId = bibRecord.getSourceRecordUuid();
		if (sourceRecordLocalId != null) {
			return sourceRecords.get().getByLocalId(sourceRecordLocalId)
				.flux();
		}
		
		// No local ID reference. Do the like.
		String sourceRecordRemoteId = bibRecord.getSourceRecordId();
		UUID sourceSystemId = bibRecord.getSourceSystemId();
		
		return Flux.from( sourceRecords.get().findByHostLmsIdAndRemoteIdLike(sourceSystemId, sourceRecordRemoteId) )
			.collectList()
			.flatMapMany( matches -> {
				
				final UUID bibId = bibRecord.getId();
				
				log.info("Performing like-based, source lookup for bib [{}] matched [{}] results, [{}]",
							bibRecord.getId(), matches.size(), matches.stream().map(SourceRecord::getId).toList() );
					
				return Flux.fromIterable( matches )
					.flatMap( potentialSource -> emitReachableBibFromSource(bibId, potentialSource) )
					.next()
					.doOnSuccess( source -> {
						if (source == null) {
							log.info("Like query results for bib [{}] filtered down to 0", bibId);
							return;
						}
						
						log.info("Like query results for bib [{}] returning source [{}]", bibId, source.getId());
					})
					.flux();
					
					
//					// Flag the need to reprocess the multiple sources. That should cause their bibs to obtain the direct link to the
//					// SourceReocrd instead.
//					return Flux.fromIterable( matches )
//						.concatMap( ambiguousSource -> sourceRecords.get().requireProcessing(ambiguousSource.getId())
//							.thenReturn( ambiguousSource ));
//				}
		
//				return Flux.fromIterable(matches);
			});
	}
	
	
	@SuppressWarnings("unused")
	private Function<BibRecord, Tags> getValueTransformer( final IngestRecord source, final MetricStatus status) {
		return bib -> MetricTags.forHostLmsAndStatus(source.getSourceSystem(), status);
	}
	
	@SuppressWarnings("unused")
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<BibRecord> process(final IngestRecord source) {
		
		// log.info("BibRecordService::process(source={}, sourceRecordId={}, clusterid={}, title={}, suppress:{}, deleted:{})",
	  //   source.getSourceSystem().getCode(),
	  //   source.getSourceRecordId(),
	  //   source.getClusterRecordId(),
	  //   source.getTitle(),
	  //   source.getSuppressFromDiscovery(),
	  //   source.getDeleted()
	  //   );
		
		final boolean suppressed = Boolean.TRUE.equals( source.getSuppressFromDiscovery() );
		final boolean deleted = Boolean.TRUE.equals( source.getDeleted() );
		
		if ( suppressed || deleted ) {

      log.info("Processing a delete/suppress");
			
			// Suppress...
			return deleteAssociatedBib(source)
//        .doOnNext( deletedBib -> log.info("Deleted bib") )
        .doOnError(err -> log.error("Problem deleting bib",err))
        
        .transform( metricsService.timedPublisher(
        		"ingest", getValueTransformer(source, suppressed ? MetricStatus.BIB_DELETED_SUPPRESSED : MetricStatus.BIB_DELETED_SOURCE) ))
        
				.flatMap( deletedBib -> {
//					statsService.notifyEvent(StatisticType.TITLE_DROPPED, source.getSourceSystem().getCode());
					
					final String removalReason = deleted ? "deleted" : "suppressed";
					log.info("removal -- Record {} flagged as {}, redact accordingly", source, removalReason);
					
					return Mono.empty();
				})
        ;
		}
		
		if ( StringUtils.trimToNull(source.getTitle()) == null ) {

      log.info("Deleting bib - no title");

			// return Mono.just(source)
			return deleteAssociatedBib(source)
        .doOnError(err -> log.error("Problem deleting bib",err))
        
        .transform( metricsService.timedPublisher( "ingest", getValueTransformer(source, MetricStatus.BIB_DELETED_NULL_TITLE) ))
				.flatMap( s -> {
					log.info("Deleted bib (No Title)");
//					statsService.notifyEvent(StatisticType.TITLE_NULL, source.getSourceSystem().getCode());
					if (log.isTraceEnabled()) {
						log.warn("None deleted record {} from {} with empty title - bailing", source, source.getSourceSystem() != null ? source.getSourceSystem().getCode() : "" );
					} else {
						log.warn("None deleted record {} from {} with empty title - bailing", source.getUuid(), source.getSourceSystem() != null ? source.getSourceSystem().getCode() : "" );
					}
					return Mono.empty();
				});
		}
		
		// None deleted or suppressed items...
		
		return getOrSeed(source)
//			.map( bib -> {
//				statsService.notifyEvent(StatisticType.INGEST_RECORD, source.getSourceSystem().getCode());
//				return bib;
//			})
			.flatMap(bib -> {
				
				final List<ProcessingStep> pipeline = new ArrayList<>();
				pipeline.add(this::step1);
				return Flux.fromIterable(pipeline).reduce(bib, (theBib, step) -> step.apply(bib, source));
			})
		 .flatMap(this::saveOrUpdate)
		 .flatMap(savedBib -> this.saveIdentifiers(savedBib, source))

     .transform( metricsService.timedPublisher( "ingest", updateStatisticsTransformer(source) ))
//		 .flatMap(finalBib -> this.updateStatistics(finalBib, source) )
     ;
	}
	
	protected Function<BibRecord, Tags> updateStatisticsTransformer(IngestRecord source) {

		return savedBib -> {
		
			if ( savedBib.getDateCreated().equals(savedBib.getDateUpdated())) {
				
				return MetricTags.forHostLmsAndStatus(source.getSourceSystem(), MetricStatus.BIB_INSERT);
			}
			
			return MetricTags.forHostLmsAndStatus(source.getSourceSystem(), MetricStatus.BIB_UPDATE);
		};
	}
	
	@Transactional(propagation = Propagation.MANDATORY)
	public Flux<UUID> findTop2HighestScoringContributorId( @NonNull ClusterRecord cr  ) {
		return Flux.from( bibRepo.findTop2ByContributesToOrderByMetadataScoreDesc(cr) )
				.map( BibRecord::getId );
	}
	
	/** How many bibs the Host LMS contributes, by idx_bib_source_system. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Long> countHostLmsBibs(@NonNull UUID sourceSystemId) {
		return Mono.from(bibRepo.getCountForHostLms(sourceSystemId)).defaultIfEmpty(0L);
	}

	/** Up to {@code limit} of the Host LMS's bibs, by idx_bib_source_system, without counting the rest. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Flux<BibRecord> findHostLmsBibs(@NonNull UUID sourceSystemId, int limit) {
		return Flux.from(bibRepo.findBySourceSystemId(sourceSystemId, Pageable.from(0, limit)));
	}

	/** Deletes up to {@code limit} of the Host LMS's bibs, each as {@link #deleteBibAndUpdateCluster} does, and answers their ids. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<List<UUID>> deleteHostLmsBibs(@NonNull UUID sourceSystemId, int limit) {
		// Read the page whole first: a delete issued while the select still streams queues on the same
		// connection behind rows nobody will ask for, and past one fetch of rows both wait for ever
		return findHostLmsBibs(sourceSystemId, limit)
			.collectList()
			.flatMapMany(Flux::fromIterable)
			.concatMap(this::deleteBibAndUpdateCluster)
			.map(BibRecord::getId)
			.collectList();
	}

	@Transactional(propagation = Propagation.MANDATORY)
	public Mono<Page<BibRecord>> getPageOfHostLmsBibs ( @NonNull UUID sourceSystemId, @NonNull Pageable page ) {
		return Mono.from( bibRepo.findAllBySourceSystemId(sourceSystemId, page) );
	}
	
	@Transactional
	public Flux<BibRecord> findAllByIdIn(@NonNull Collection<UUID> ids) {
		return Flux.from( bibRepo.findAllByIdIn(ids) );
	}

	@Transactional
	public Flux<BibRecord> findAllIncludingClusterByIdIn(@NonNull Collection<UUID> ids) {
		return Flux.from( bibRepo.getAllByIdIn(ids) );
	}
	
	@Transactional
	public Mono<Page<BibRecord>> getPageOfBibs(@NonNull Pageable page) {
		return Mono.from( bibRepo.queryAll(page) );
	}

	public Flux<MissingAvailabilityInfo> findMissingAvailability ( int limit, Instant graceCutoff ) {
		return Flux.from( bibRepo.findMissingAvailability( limit, graceCutoff ));
	}

	public Publisher<Void> cleanup() {
		return bibRepo.cleanUp();
	}

	public Publisher<Void> commit() {
		return bibRepo.commit();
	}

}
