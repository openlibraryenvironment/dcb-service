package org.olf.dcb.graphql;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;

import org.olf.dcb.core.api.serde.DailyPatronRequestStat;
import org.olf.dcb.core.clustering.model.MatchPoint;
import org.olf.dcb.core.model.*;
import org.olf.dcb.core.clustering.model.*;
import org.olf.dcb.core.svc.HostLmsPingService;
import org.olf.dcb.dataimport.job.model.SourceRecord;
import org.olf.dcb.request.resolution.SharedIndexService;
import org.olf.dcb.storage.AgencyGroupMemberRepository;
import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.storage.LibraryGroupMemberRepository;
import org.olf.dcb.storage.postgres.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;

import static org.olf.dcb.utils.PropertyAccessUtils.getValueOrNull;

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.data.repository.jpa.criteria.QuerySpecification;
import io.micronaut.core.annotation.TypeHint;
import io.micronaut.core.annotation.TypeHint.AccessType;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import services.k_int.data.querying.QueryService;


@Singleton
@TypeHint(typeNames = { "org.apache.lucene.search.Query", "org.apache.lucene.search.MultiTermQuery" }, accessType = {
		AccessType.ALL_DECLARED_CONSTRUCTORS, AccessType.ALL_DECLARED_FIELDS, AccessType.ALL_DECLARED_METHODS })
public class DataFetchers {
	/** At most this many audit events a page, whatever a caller asks for. */
	static final int MAX_AUDIT_PAGE_SIZE = 1000;


	private static Logger log = LoggerFactory.getLogger(DataFetchers.class);

	private final PostgresAgencyRepository postgresAgencyRepository;
	private final PostgresPatronRequestRepository postgresPatronRequestRepository;
	private final PostgresSupplierRequestRepository postgresSupplierRequestRepository;
	private final PostgresInactiveSupplierRequestRepository postgresInactiveSupplierRequestRepository;
	private final AgencyGroupMemberRepository agencyGroupMemberRepository;
	private final PostgresBibRepository postgresBibRepository;
	private final HostLmsRepository hostLmsRepository;
	private final PostgresLocationRepository postgresLocationRepository;
	private final PostgresAgencyGroupRepository postgresAgencyGroupRepository;
	private final PostgresProcessStateRepository postgresProcessStateRepository;
	private final PostgresPatronRequestAuditRepository postgresPatronRequestAuditRepository;
	private final PostgresPatronIdentityRepository postgresPatronIdentityRepository;
	private final PostgresClusterRecordRepository postgresClusterRecordRepository;
	private final PostgresReferenceValueMappingRepository postgresReferenceValueMappingRepository;
	private final PostgresNumericRangeMappingRepository postgresNumericRangeMappingRepository;
	private final PostgresMatchPointRepository postgresMatchPointRepository;

	private final PostgresLibraryRepository postgresLibraryRepository;

	private final PostgresConsortiumRepository postgresConsortiumRepository;

	private final PostgresLibraryGroupRepository postgresLibraryGroupRepository;

	private final LibraryGroupMemberRepository libraryGroupMemberRepository;

	private final PostgresLibraryGroupMemberRepository postgresLibraryGroupMemberRepository;
	private final PostgresPersonRepository postgresPersonRepository;

	private final PostgresLibraryContactRepository postgresLibraryContactRepository;

	private final PostgresDataChangeLogRepository postgresDataChangeLogRepository;

	private final PostgresConsortiumContactRepository postgresConsortiumContactRepository;

	private final PostgresFunctionalSettingRepository postgresFunctionalSettingRepository;
	private final PostgresConsortiumFunctionalSettingRepository postgresConsortiumFunctionalSettingRepository;
	private final PostgresRoleRepository postgresRoleRepository;

	private final PostgresSourceRecordRepository postgresSourceRecordRepository;
	private final PostgresAlarmRepository postgresAlarmRepository;
	private final QueryService qs;
	private final AgencyScopeResolver agencyScopeResolver;
	private final MappingAccessService mappingAccessService;
	private final HostLmsPingService hostLmsPingService;
	private final SharedIndexService sharedIndexService;

	public DataFetchers(AgencyScopeResolver agencyScopeResolver,
											MappingAccessService mappingAccessService,
											HostLmsPingService hostLmsPingService,
											PostgresAgencyRepository postgresAgencyRepository,
											AgencyGroupMemberRepository agencyGroupMemberRepository,
											PostgresPatronRequestRepository postgresPatronRequestRepository,
											PostgresSupplierRequestRepository postgresSupplierRequestRepository,
											PostgresInactiveSupplierRequestRepository postgresInactiveSupplierRequestRepository,
											PostgresBibRepository postgresBibRepository,
											HostLmsRepository hostLmsRepository,
											PostgresLocationRepository postgresLocationRepository,
											PostgresAgencyGroupRepository postgresAgencyGroupRepository,
											PostgresProcessStateRepository postgresProcessStateRepository,
											PostgresPatronRequestAuditRepository postgresPatronRequestAuditRepository,
											PostgresPatronIdentityRepository postgresPatronIdentityRepository,
											PostgresClusterRecordRepository postgresClusterRecordRepository,
											PostgresNumericRangeMappingRepository postgresNumericRangeMappingRepository,
											PostgresReferenceValueMappingRepository postgresReferenceValueMappingRepository,
											PostgresLibraryRepository postgresLibraryRepository,
											PostgresConsortiumRepository postgresConsortiumRepository,
											PostgresPersonRepository postgresPersonRepository,
											PostgresLibraryGroupRepository postgresLibraryGroupRepository, LibraryGroupMemberRepository libraryGroupMemberRepository,
											PostgresLibraryGroupMemberRepository postgresLibraryGroupMemberRepository,
											PostgresLibraryContactRepository postgresLibraryContactRepository, PostgresDataChangeLogRepository postgresDataChangeLogRepository,
											PostgresMatchPointRepository postgresMatchPointRepository, PostgresConsortiumContactRepository postgresConsortiumContactRepository,
											PostgresFunctionalSettingRepository postgresFunctionalSettingRepository,
											PostgresConsortiumFunctionalSettingRepository postgresConsortiumFunctionalSettingRepository,
											PostgresRoleRepository postgresRoleRepository,
											PostgresSourceRecordRepository postgresSourceRecordRepository,
											PostgresAlarmRepository postgresAlarmRepository,
											QueryService qs, SharedIndexService sharedIndexService) {
		this.qs = qs;
		this.agencyScopeResolver = agencyScopeResolver;
		this.mappingAccessService = mappingAccessService;
		this.hostLmsPingService = hostLmsPingService;
		this.sharedIndexService = sharedIndexService;
		this.postgresAgencyRepository = postgresAgencyRepository;
		this.agencyGroupMemberRepository = agencyGroupMemberRepository;
		this.postgresPatronRequestRepository = postgresPatronRequestRepository;
		this.postgresSupplierRequestRepository = postgresSupplierRequestRepository;
		this.postgresInactiveSupplierRequestRepository = postgresInactiveSupplierRequestRepository;
		this.postgresBibRepository = postgresBibRepository;
		this.hostLmsRepository = hostLmsRepository;
		this.postgresLocationRepository = postgresLocationRepository;
		this.postgresAgencyGroupRepository = postgresAgencyGroupRepository;
		this.postgresProcessStateRepository = postgresProcessStateRepository;
		this.postgresPatronRequestAuditRepository = postgresPatronRequestAuditRepository;
		this.postgresPatronIdentityRepository = postgresPatronIdentityRepository;
		this.postgresClusterRecordRepository = postgresClusterRecordRepository;
		this.postgresReferenceValueMappingRepository = postgresReferenceValueMappingRepository;
		this.postgresNumericRangeMappingRepository = postgresNumericRangeMappingRepository;
		this.postgresLibraryRepository = postgresLibraryRepository;
		this.postgresConsortiumRepository = postgresConsortiumRepository;
		this.postgresPersonRepository = postgresPersonRepository;
		this.postgresLibraryGroupRepository = postgresLibraryGroupRepository;
		this.libraryGroupMemberRepository = libraryGroupMemberRepository;
		this.postgresLibraryGroupMemberRepository = postgresLibraryGroupMemberRepository;
		this.postgresLibraryContactRepository = postgresLibraryContactRepository;
		this.postgresDataChangeLogRepository = postgresDataChangeLogRepository;
		this.postgresMatchPointRepository = postgresMatchPointRepository;
		this.postgresConsortiumContactRepository = postgresConsortiumContactRepository;
		this.postgresFunctionalSettingRepository = postgresFunctionalSettingRepository;
		this.postgresConsortiumFunctionalSettingRepository = postgresConsortiumFunctionalSettingRepository;
		this.postgresRoleRepository = postgresRoleRepository;
		this.postgresSourceRecordRepository = postgresSourceRecordRepository;
		this.postgresAlarmRepository = postgresAlarmRepository;
	}


        public DataFetcher<CompletableFuture<Page<DataAgency>>> getAgenciesDataFetcher() {
                return env -> {
                	GraphQLRoles.require(env, "getAgenciesDataFetcher", GraphQLRoles.STAFF);

                        Integer pageno = env.getArgument("pageno");
                        Integer pagesize = env.getArgument("pagesize");
                        String query = env.getArgument("query");
                        String order = env.getArgument("order");
                        String direction = env.getArgument("orderBy");

                        
                        if ( pageno == null ) pageno = 0;
                        if ( pagesize == null ) pagesize = 10;
                        if ( order == null ) order = "name";
                        if ( direction == null ) direction = "ASC";

												Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

                        Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue()).order(order, orderBy);
                
                        if ((query != null) && (query.length() > 0)) {
                                var spec = qs.evaluate(query, DataAgency.class);
                                return Mono.from(postgresAgencyRepository.findAll(spec, pageable)).toFuture();
                        }
                        
                        return Mono.from(postgresAgencyRepository.findAll(pageable)).toFuture();
                };
        }

	public DataFetcher<CompletableFuture<DataAgency>> getAgencyDataFetcherForGroupMember() {
		return env -> {
			AgencyGroupMember agm = (AgencyGroupMember) env.getSource();
			return Mono.from(agencyGroupMemberRepository.findAgencyById(agm.getId())).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<List<MatchPoint>>> getMatchPointsForBibRecordDataFetcher() {
		return env -> {
			BibRecord br = (BibRecord) env.getSource();
			return Flux.from(postgresMatchPointRepository.findAllByBibId(br.getId())).collectList().toFuture();
		};
	}

	public DataFetcher<CompletableFuture<List<AgencyGroupMember>>> getAgencyGroupMembersDataFetcher() {
		return env -> {
			log.debug("getAgencyGroupMembersDataFetcher args={}/ctx={}/root={}/src={}", env.getArguments(), env.getGraphQlContext(), env.getRoot(), env.getSource());
			return Flux.from(agencyGroupMemberRepository.findByGroup(env.getSource())).collectList().toFuture();
		};
	}

	public DataFetcher<CompletableFuture<Page<PatronRequest>>> getPatronRequestsDataFetcher() {
		return env -> {
			GraphQLRoles.require(env, "getPatronRequestsDataFetcher", GraphQLRoles.STAFF);

			Integer pageno = env.getArgument("pageno");
			Integer pagesize = env.getArgument("pagesize");
			String query = env.getArgument("query");
			String order = env.getArgument("order");
			String direction = env.getArgument("orderBy");

			if ( pageno == null ) pageno = Integer.valueOf(0);
			if ( pagesize == null ) pagesize = Integer.valueOf(10);
			if ( order == null ) order = "dateCreated";
			if ( "bibClusterId".equals(order) ) order = "submittedBibClusterId";
			if ( direction == null ) direction = "ASC";

			Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

			Pageable pageable = Pageable
				.from(pageno.intValue(), pagesize.intValue())
				.order(order, orderBy);
                
			// The filter the caller asked for, narrowed to what they are allowed to see.
			// Applied here rather than trusted to the caller: the previous arrangement ran
			// the client's query verbatim, so the scoping DCB Admin for Libraries did in
			// its own queries was a convention that could be dropped by anyone who looked.
			final var requested = ((query != null) && (query.length() > 0))
				? qs.<PatronRequest>evaluate(query, PatronRequest.class)
				: null;

			final var spec = AgencyAccessScope.restrict(env, requested,
				AgencyAccessScope.PATRON_REQUEST_OWNERSHIP);

			if (spec == null) {
				return Mono.from(postgresPatronRequestRepository.findAll(pageable)).toFuture();
			}

			return Mono.from(postgresPatronRequestRepository.findAll(spec, pageable)).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<Page<PatronRequestAudit>>> getAuditsDataFetcher() {
		return env -> {
			GraphQLRoles.require(env, "getAuditsDataFetcher", GraphQLRoles.STAFF);

			log.debug("getAuditsDataFetcher {}",env);
			Integer pageno = env.getArgument("pageno");
			Integer pagesize = env.getArgument("pagesize");
			String query = env.getArgument("query");
			String order = env.getArgument("order");
			String direction = env.getArgument("orderBy");

			if ( pageno == null ) pageno = Integer.valueOf(0);
			if ( pagesize == null ) pagesize = Integer.valueOf(10);
			if ( order == null ) order = "auditDate";
			if ( direction == null ) direction = "ASC";

			Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

			// A library reads its events across requests a page at a time; id breaks ties, since many
			// events share a timestamp and a page boundary must fall in the same place every time
			Pageable pageable = Pageable
				.from(Math.max(0, pageno.intValue()), Math.min(Math.max(1, pagesize.intValue()), MAX_AUDIT_PAGE_SIZE))
				.order(order, orderBy)
				.order("id", orderBy);

			// Audits carried no role check and no scope at all: any authenticated caller
			// could read every state transition of every request in the consortium, and
			// DCB Admin for Libraries reaches one by id straight from a URL. Scoped
			// through the request the audit belongs to - see PATRON_REQUEST_AUDIT_OWNERSHIP,
			// which is derived from the request's own ownership rather than restated.
			final var requested = ((query != null) && (query.length() > 0))
				? qs.<PatronRequestAudit>evaluate(query, PatronRequestAudit.class)
				: null;

			final var spec = AgencyAccessScope.restrict(env, requested,
				AgencyAccessScope.PATRON_REQUEST_AUDIT_OWNERSHIP);

			if (spec == null) {
				return Mono.from(postgresPatronRequestAuditRepository.findAll(pageable)).toFuture();
			}

			return Mono.from(postgresPatronRequestAuditRepository.findAll(spec, pageable)).toFuture();
		};
	}

	// DCB Admin 2.3.0 exports the log in pages of 1000 (EXPORT_PAGE_SIZE); its grid asks for 200 at most
	private static final int MAX_DATA_CHANGE_LOG_PAGE = 1000;
	private static final java.util.Set<String> DATA_CHANGE_LOG_SORTS = java.util.Set.of("timestampLogged", "entityType",
		"entityId", "actionInfo", "changeCategory", "reason", "lastEditedBy", "changeReferenceUrl", "id");

	public DataFetcher<CompletableFuture<Page<DataChangeLog>>> getDataChangeLogDataFetcher() {
		return env -> {
			// ADMINISTRATIVE rather than STAFF, keeping the restriction this fetcher
			// already had. The audit trail names who changed what and when, and read-only
			// was never granted it; a branch that adds authorisation must not remove any.
			GraphQLRoles.require(env, "getDataChangeLogDataFetcher", GraphQLRoles.ADMINISTRATIVE);

			log.debug("getDataChangeLogDataFetcher {}",env);
			Integer pageno = env.getArgument("pageno");
			Integer pagesize = env.getArgument("pagesize");
			String query = env.getArgument("query");
			String order = env.getArgument("order");
			String direction = env.getArgument("orderBy");

			if ( pageno == null ) pageno = Integer.valueOf(0);
			if ( pagesize == null ) pagesize = Integer.valueOf(10);
			// Newest first: the log is read to find what just happened
			if ( order == null ) order = "timestampLogged";
			if ( direction == null ) direction = "DESC";

			if (pagesize < 1 || pagesize > MAX_DATA_CHANGE_LOG_PAGE) {
				throw new HttpStatusException(HttpStatus.BAD_REQUEST,
					"pagesize must be between 1 and " + MAX_DATA_CHANGE_LOG_PAGE);
			}
			if (!DATA_CHANGE_LOG_SORTS.contains(order)) {
				throw new HttpStatusException(HttpStatus.BAD_REQUEST, "The data change log cannot be sorted by " + order);
			}

			Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction.toUpperCase(java.util.Locale.ROOT));

			Pageable pageable = Pageable
				.from(pageno.intValue(), pagesize.intValue())
				.order(order, orderBy);

			// CONSORTIUM, not ADMINISTRATIVE: the latter admits LIBRARY_ADMIN, and this log
			// is consortium-wide by construction - no agency column, no join to one, so
			// there is no predicate that could narrow it to the caller's own library. It
			// also carries the account-provisioning trail written by audit_trigger(), which
			// would otherwise be readable by every account this service provisions.
			//
			// This is a capability removal for library administrators. Checked before it
			// landed: dcb-admin-for-libraries has a /dataChangeLog route, but it renders
			// "coming soon" and issues no query. When that screen is built the answer is a
			// scoped projection, not re-widening this gate.
			GraphQLRoles.require(env, "getDataChangeLog", GraphQLRoles.CONSORTIUM);

			if ((query != null) && (query.length() > 0)) {
				var spec = qs.evaluate(query, DataChangeLog.class);
				return Mono.from(postgresDataChangeLogRepository.findAll(spec, pageable)).toFuture();
			}

			return Mono.from(postgresDataChangeLogRepository.findAll(pageable)).toFuture();
		};
	}


        public DataFetcher<CompletableFuture<Page<PatronIdentity>>> getPatronIdentitiesDataFetcher() {
                return env -> {
                	GraphQLRoles.require(env, "getPatronIdentitiesDataFetcher", GraphQLRoles.STAFF);

                        Integer pageno = env.getArgument("pageno");
                        Integer pagesize = env.getArgument("pagesize");
                        String query = env.getArgument("query");
                        String order = env.getArgument("order");
                        String direction = env.getArgument("orderBy");


												if ( pageno == null ) pageno = Integer.valueOf(0);
                        if ( pagesize == null ) pagesize = Integer.valueOf(10);
                        if ( order == null ) order = "";
                        if ( direction == null ) direction = "ASC";

												Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

                        Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue());
                
                        // Barcodes and names. The request detail page looks one up by local id,
                        // which is a lookup anyone could make for any patron in the consortium.
                        final var requested = ((query != null) && (query.length() > 0))
                                ? qs.<PatronIdentity>evaluate(query, PatronIdentity.class)
                                : null;

                        final var spec = AgencyAccessScope.restrictAllowingUnattributed(env, requested,
                                AgencyAccessScope.PATRON_IDENTITY_OWNERSHIP);

                        if (spec == null) {
                                return Mono.from(postgresPatronIdentityRepository.findAll(pageable)).toFuture();
                        }

                        return Mono.from(postgresPatronIdentityRepository.findAll(spec, pageable)).toFuture();
                };
        }

        public DataFetcher<CompletableFuture<Page<SupplierRequest>>> getSupplierRequestsDataFetcher() {
                return env -> {
                	GraphQLRoles.require(env, "getSupplierRequestsDataFetcher", GraphQLRoles.STAFF);

                        Integer pageno = env.getArgument("pageno");
                        Integer pagesize = env.getArgument("pagesize");
                        String query = env.getArgument("query");
                        String order = env.getArgument("order");
                        String direction = env.getArgument("orderBy");

												if ( pageno == null ) pageno = Integer.valueOf(0);
                        if ( pagesize == null ) pagesize = Integer.valueOf(10);
                        if ( order == null ) order = "dateCreated";
                        if ( direction == null ) direction = "ASC";

												Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

                        Pageable pageable = Pageable
                                .from(pageno.intValue(), pagesize.intValue())
                                .order(order, orderBy);
                
                        // Scoped for the same reason the patron request fetcher is: this ran
                        // whatever filter the client sent, so a library could read the supply
                        // side of every other library's transactions by dropping its own filter.
                        final var requested = ((query != null) && (query.length() > 0))
                                ? qs.<SupplierRequest>evaluate(query, SupplierRequest.class)
                                : null;

                        final var spec = AgencyAccessScope.restrict(env, requested,
                                AgencyAccessScope.SUPPLIER_REQUEST_OWNERSHIP);

                        if (spec == null) {
                                return Mono.from(postgresSupplierRequestRepository.findAll(pageable)).toFuture();
                        }

                        return Mono.from(postgresSupplierRequestRepository.findAll(spec, pageable)).toFuture();
                };
        }

				public DataFetcher<CompletableFuture<Page<InactiveSupplierRequest>>> getInactiveSupplierRequestsDataFetcher() {
					return env -> {
						GraphQLRoles.require(env, "getInactiveSupplierRequestsDataFetcher", GraphQLRoles.STAFF);

						Integer pageno = env.getArgument("pageno");
						Integer pagesize = env.getArgument("pagesize");
						String query = env.getArgument("query");
						String order = env.getArgument("order");
						String direction = env.getArgument("orderBy");

						if ( pageno == null ) pageno = Integer.valueOf(0);
						if ( pagesize == null ) pagesize = Integer.valueOf(10);
						if ( order == null ) order = "dateCreated";
						if ( direction == null ) direction = "ASC";

						Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

						Pageable pageable = Pageable
							.from(pageno.intValue(), pagesize.intValue())
							.order(order, orderBy);

						// Same ownership as an active supplier request - the row is the record of
						// an attempt that did not complete, and a failed attempt is no less the
						// two parties' business than a successful one.
						final var requested = ((query != null) && (query.length() > 0))
							? qs.<InactiveSupplierRequest>evaluate(query, InactiveSupplierRequest.class)
							: null;

						final var spec = AgencyAccessScope.restrict(env, requested,
							AgencyAccessScope.SUPPLIER_REQUEST_OWNERSHIP);

						if (spec == null) {
							return Mono.from(postgresInactiveSupplierRequestRepository.findAll(pageable)).toFuture();
						}

						return Mono.from(postgresInactiveSupplierRequestRepository.findAll(spec, pageable)).toFuture();
					};
				}

        public DataFetcher<CompletableFuture<Page<AgencyGroup>>> getPaginatedAgencyGroupsDataFetcher() {
                return env -> {
                	GraphQLRoles.require(env, "getPaginatedAgencyGroupsDataFetcher", GraphQLRoles.STAFF);

                        Integer pageno = env.getArgument("pageno");
                        Integer pagesize = env.getArgument("pagesize");
                        String query = env.getArgument("query");
												String order = env.getArgument("order");
												String direction = env.getArgument("orderBy");

												if ( pageno == null ) pageno = Integer.valueOf(0);
                        if ( pagesize == null ) pagesize = Integer.valueOf(10);
                        if ( order == null ) order = "name";
                        if ( direction == null ) direction = "ASC";

												Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

                        Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue()).order(order, orderBy);

                        if ((query != null) && (query.length() > 0)) {
                                var spec = qs.evaluate(query, AgencyGroup.class);
                                return Mono.from(postgresAgencyGroupRepository.findAll(spec, pageable)).toFuture();
                        }

                        return Mono.from(postgresAgencyGroupRepository.findAll(pageable)).toFuture();
                };
        }


        public DataFetcher<CompletableFuture<List<BibRecord>>> getClusterMembersDataFetcher() {
                return env -> {
                        log.debug("getClusterMembersDataFetcher args={}/ctx={}/root={}/src={}", env.getArguments(), env.getGraphQlContext(), env.getRoot(), env.getSource());
                        return Flux.from(postgresBibRepository.findAllByContributesTo(env.getSource())).collectList().toFuture();
                };
        }

				public DataFetcher<CompletableFuture<SourceRecord>> getSourceRecordForBibDataFetcher() {
					return env -> {
						BibRecord br = (BibRecord) env.getSource();
						//ToDo: This isn't ideal.. need to find a better way
						String sourceRecordId="%"+br.getSourceRecordId();
						UUID sourceSystemUUID=br.getSourceSystemId();
						log.debug("Find raw source with ID {} from {}",sourceRecordId,sourceSystemUUID);
						return Flux.from(postgresSourceRecordRepository.findByHostLmsIdAndRemoteIdLike(sourceSystemUUID,sourceRecordId))
								.next()
								.toFuture();
					};
				}


        public DataFetcher<CompletableFuture<Page<Location>>> getLocationsDataFetcher() {
                return env -> {
                	GraphQLRoles.require(env, "getLocationsDataFetcher", GraphQLRoles.STAFF);

                        Integer pageno = env.getArgument("pageno");
                        Integer pagesize = env.getArgument("pagesize");
                        String query = env.getArgument("query");
                        String order = env.getArgument("order");
                        String direction = env.getArgument("orderBy");

												if ( pageno == null ) pageno = Integer.valueOf(0);
                        if ( pagesize == null ) pagesize = Integer.valueOf(10);
                        if ( order == null ) order = "name";
                        if ( direction == null ) direction = "ASC";

												Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

                        log.debug("getLocationsDataFetcher({},{},{})", pageno,pagesize,query);
                        Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue()).order(order, orderBy);

                        // Deliberately unscoped - see AgencyAccessScope. Locations are shared
                        // across libraries by design, and a pickup-anywhere request's pickup
                        // location belongs to a third library by definition.
                        if ((query != null) && (query.length() > 0)) {
                                var spec = qs.evaluate(query, Location.class);
                                return Mono.from(postgresLocationRepository.findAll(spec, pageable)).toFuture();
                        }

                        return Mono.from(postgresLocationRepository.findAll(pageable)).toFuture();
                };
        }


        public DataFetcher<CompletableFuture<Page<DataHostLms>>> getHostLMSDataFetcher() {
                return env -> {
                	GraphQLRoles.require(env, "getHostLMSDataFetcher", GraphQLRoles.STAFF);

                        Integer pageno = env.getArgument("pageno");
                        Integer pagesize = env.getArgument("pagesize");
                        String query = env.getArgument("query");
                        String order = env.getArgument("order");
                        String direction = env.getArgument("orderBy");

												if ( pageno == null ) pageno = Integer.valueOf(0);
                        if ( pagesize == null ) pagesize = Integer.valueOf(10);
                        if ( order == null ) order = "code";
                        if ( direction == null ) direction = "ASC";

												Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

                        log.debug("InstanceClusterDataFetcher::get({},{},{})", pageno,pagesize,query);
                        Pageable pageable = Pageable
                                .from(pageno.intValue(), pagesize.intValue())
                                .order(order, orderBy)
                                ;

                        if ((query != null) && (query.length() > 0)) {
                                var spec = qs.evaluate(query, DataHostLms.class);
                                return Mono.from(hostLmsRepository.findAll(spec, pageable)).toFuture();
                        }

                        log.debug("Returning simple clusterRecord list");

                        return Mono.from(hostLmsRepository.findAll(pageable)).toFuture();
                };
        }

	public DataFetcher<CompletableFuture<Page<ProcessState>>> getProcessStateDataFetcher() {
                return env -> {
                	GraphQLRoles.require(env, "getProcessStateDataFetcher", GraphQLRoles.STAFF);

                        Integer pageno = env.getArgument("pageno");
                        Integer pagesize = env.getArgument("pagesize");
                        String query = env.getArgument("query");

												
												if ( pageno == null ) pageno = Integer.valueOf(0);
                        if ( pagesize == null ) pagesize = Integer.valueOf(10);

                        log.debug("ProcessStateDataFetcher::get({},{},{})", pageno,pagesize,query);
                        Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue());

                        if ((query != null) && (query.length() > 0)) {
                                var spec = qs.evaluate(query, ProcessState.class);
                                return Mono.from(postgresProcessStateRepository.findAll(spec, pageable)).toFuture();
                        }

                        log.debug("Returning simple processState list");

                        return Mono.from(postgresProcessStateRepository.findAll(pageable)).toFuture();
                };
	}

        public DataFetcher<CompletableFuture<List<SupplierRequest>>> getSupplierRequestsForPR() {
                return env -> {
			PatronRequest parent = env.getSource();
                        log.debug("getSupplierRequestsForPR {}",parent);
                        return Flux.from(postgresSupplierRequestRepository.findAllByPatronRequest(parent))
				.collectList()
				.toFuture();
                };
        }

        public DataFetcher<CompletableFuture<List<PatronRequestAudit>>> getAuditMessagesForPR() {
                return env -> {
			PatronRequest parent = env.getSource();
                        log.debug("getAuditMessagesForPR {}",parent);
                        return Flux.from(postgresPatronRequestAuditRepository.findAllByPatronRequestOrderByAuditDate(parent))
				.collectList()
				.toFuture();
                };
        }


	public DataFetcher<CompletableFuture<ClusterRecord>> getClusterRecordForPR(){
		return env -> {
			PatronRequest parent = (PatronRequest) env.getSource();
			log.debug("Get the Bib Cluster Record for {}", parent);
			return sharedIndexService.findRequestCluster(parent).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<UUID>> getBibClusterIdForPR() {
		return env -> {
			PatronRequest request = env.getSource();
			return sharedIndexService.findRequestCluster(request)
				.map(ClusterRecord::getId)
				.switchIfEmpty(Mono.justOrEmpty(request.getSubmittedBibClusterId()))
				.toFuture();
		};
	}

	public DataFetcher<CompletableFuture<PatronRequest>> getPatronRequestForSupplierRequestDataFetcher() {
                return env -> {
                        SupplierRequest sr = (SupplierRequest) env.getSource();
                        return Mono.from(postgresPatronRequestRepository.getPRForSRID(sr.getId())).toFuture();
                };
	}

	public DataFetcher<CompletableFuture<PatronRequest>> getPatronRequestForInactiveSupplierRequestDataFetcher() {
		return env -> {
			InactiveSupplierRequest sr = (InactiveSupplierRequest) env.getSource();
			return Mono.from(postgresPatronRequestRepository.getPatronRequestByInactiveSupplierRequestId(sr.getId())).toFuture();
		};
	}

  public DataFetcher<CompletableFuture<PatronIdentity>> getPatronIdentityForPatronRequestRequest() {
    return env -> {
      PatronRequest pr = (PatronRequest) env.getSource();
      if ( pr.getRequestingIdentity() != null ) {
        UUID pid = pr.getRequestingIdentity().getId();
        return Mono.from(postgresPatronIdentityRepository.findById(pid)).toFuture();
      }                 
      else {            
        Mono<PatronIdentity> r = Mono.empty();
        return r.toFuture();
      }                 
    };          
  }                     

	public DataFetcher<CompletableFuture<PatronIdentity>> getVPatronForSupplierRequest() {
		return env -> {
			SupplierRequest sr = (SupplierRequest) env.getSource();
			if ( sr.getVirtualIdentity() != null ) {
				UUID vpatronid = sr.getVirtualIdentity().getId();
				return Mono.from(postgresPatronIdentityRepository.findById(vpatronid)).toFuture();
			}
			else {
				Mono<PatronIdentity> r = Mono.empty();
				return r.toFuture();
			}
		};
	}

	public DataFetcher<CompletableFuture<DataAgency>> getAgencyForLocation() {
                // ToDo: FillOut
                return env -> {
                        Location l = (Location) env.getSource();
			if ( l.getAgency() != null ) {
                        	UUID agencyUUID = l.getAgency().getId();
                        	return Mono.from(postgresAgencyRepository.findById(agencyUUID)).toFuture();
			}
			else {
				Mono<DataAgency> r = Mono.empty();
				return r.toFuture();
			}
                };
	}

        public DataFetcher<CompletableFuture<DataHostLms>> getHostSystemForLocation() {
                // ToDo: FillOut
                return env -> {
                        Location l = (Location) env.getSource();
			if ( l.getHostSystem() != null ) {
                        	UUID hostSystemUUID = l.getHostSystem().getId();
                        	return Mono.from(hostLmsRepository.findById(hostSystemUUID)).toFuture();
			}
			else {
				Mono<DataHostLms> r = Mono.empty();
				return r.toFuture();
			}
                };
        }

        
        public DataFetcher<CompletableFuture<Location>> getParentForLocation() {
                // ToDo: FillOut
                return env -> {
                        Location l = (Location) env.getSource();
			if ( l.getParentLocation() != null ) {
	                        UUID parentLocationUUID = l.getParentLocation().getId();
        	                return Mono.from(postgresLocationRepository.findById(parentLocationUUID)).toFuture();
			}
			else {
				Mono<Location> r = Mono.empty();
				return r.toFuture();
			}
                };
        }

        public DataFetcher<CompletableFuture<Page<NumericRangeMapping>>> getNumericRangeMappingsDataFetcher() {
                return env -> {
                	GraphQLRoles.require(env, "getNumericRangeMappingsDataFetcher", GraphQLRoles.STAFF);

                        Integer pageno = env.getArgument("pageno");
                        Integer pagesize = env.getArgument("pagesize");
                        String query = env.getArgument("query");
                        String order = env.getArgument("order");
                        String direction = env.getArgument("orderBy");

												if ( pageno == null ) pageno = Integer.valueOf(0);
                        if ( pagesize == null ) pagesize = Integer.valueOf(10);
                        if ( order == null ) order = "id";
                        if ( direction == null ) direction = "ASC";

												Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

                        Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue())
                                .order(order, orderBy);

                        final var requested = ((query != null) && (query.length() > 0))
                                ? qs.<NumericRangeMapping>evaluate(query, NumericRangeMapping.class)
                                : null;

                        // Scoped to the caller's own Host LMS systems, exactly as reference
                        // value mappings are. This half of the pair was left open.
                        return mappingAccessService.restrictNumericRanges(env, requested)
                                .flatMap(spec -> spec
                                        .map(narrowed -> Mono.from(postgresNumericRangeMappingRepository.findAll(narrowed, pageable)))
                                        .orElseGet(() -> Mono.from(postgresNumericRangeMappingRepository.findAll(pageable))))
                                .toFuture();
                };
        }
	public DataFetcher<CompletableFuture<Page<ReferenceValueMapping>>> getReferenceValueMappingsDataFetcher() {
		return env -> {
			GraphQLRoles.require(env, "getReferenceValueMappingsDataFetcher", GraphQLRoles.STAFF);

			Integer pageno = env.getArgument("pageno");
			Integer pagesize = env.getArgument("pagesize");
			String query = env.getArgument("query");
			String order = env.getArgument("order");
			String direction = env.getArgument("orderBy");

			if (pageno == null) pageno = 0;
			if (pagesize == null) pagesize = 10;
			if (order == null) order = "id";
			if (direction == null) direction = "ASC";

			// Creates the sorting direction
			Sort.Order.Direction orderBy = Sort.Order.Direction.valueOf(direction);

			final var requested = ((query != null) && (query.length() > 0))
				? qs.<ReferenceValueMapping>evaluate(query, ReferenceValueMapping.class)
				: null;

			final Integer finalPageno = pageno;
			final Integer finalPagesize = pagesize;
			final String finalOrder = order;

			// Narrowed to the systems this caller administers before any of the three
			// query paths below runs, so none of them can be the one that forgets
			return mappingAccessService.restrict(env, requested)
				.flatMap(spec -> findReferenceValueMappings(spec, finalOrder, orderBy,
					finalPageno, finalPagesize))
				.toFuture();
		};
	}

	private Mono<Page<ReferenceValueMapping>> findReferenceValueMappings(
		Optional<QuerySpecification<ReferenceValueMapping>> spec, String order,
		Sort.Order.Direction orderBy, Integer pageno, Integer pagesize) {

		// This is special handling for lastImported sort to ensure that it is sorted NULLS LAST in DESC order
		// Implemented in data fetcher as I was unable to implement at repository level
		// Postgres seems to do NULLS FIRST by default for descending order
		if (order.equals("lastImported")) {
			final var everything = spec
				.map(s -> Mono.from(postgresReferenceValueMappingRepository.findAll(s, Pageable.unpaged())))
				.orElseGet(() -> Mono.from(postgresReferenceValueMappingRepository.findAll(Pageable.unpaged())));

			return everything.flatMap(page -> {
				// Sort the records with lastImported values NULLS LAST and respect the sort direction
				List<ReferenceValueMapping> sortedList = page.getContent().stream()
					.sorted(orderBy == Sort.Order.Direction.DESC
						? Comparator.comparing(ReferenceValueMapping::getLastImported,
						Comparator.nullsLast(Comparator.reverseOrder()))
						: Comparator.comparing(ReferenceValueMapping::getLastImported,
						Comparator.nullsLast(Comparator.naturalOrder())))
					.collect(Collectors.toList());

				// Then applies pagination
				int fromIndex = pageno * pagesize;
				int toIndex = Math.min(fromIndex + pagesize, sortedList.size());
				List<ReferenceValueMapping> paginatedList = fromIndex >= sortedList.size()
					? List.of()
					: sortedList.subList(fromIndex, toIndex);
				Page<ReferenceValueMapping> resultPage = Page.of(paginatedList, Pageable.from(pageno, pagesize), (long) sortedList.size());
				return Mono.just(resultPage);
			});
		}

		// If it's not a last imported sort, we don't want to do the above as it's not great for performance.
		// So we should just handle it as usual.
		Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue())
			.order(order, orderBy);

		return spec
			.map(s -> Mono.from(postgresReferenceValueMappingRepository.findAll(s, pageable)))
			.orElseGet(() -> Mono.from(postgresReferenceValueMappingRepository.findAll(pageable)));
	}


	public DataFetcher<CompletableFuture<List<Location>>> getAgencyLocationsDataFetcher() {
		return env -> {
			log.debug("getAgencyLocationsDataFetcher args={}/ctx={}/root={}/src={}", env.getArguments(), env.getGraphQlContext(), env.getRoot(), env.getSource());
			return Flux.from(postgresLocationRepository.queryAllByAgency(env.getSource())).collectList().toFuture();
		};
	}

	/**
	 * This isn't nice, but it's done like this so locate can avoid having to put logic in the front end.
   * if Pick up anywhere is enabled, return all locations, otherwise only return the patrons agency locations
	 */
	public DataFetcher<CompletableFuture<List<Location>>> getPickupLocationsDataFetcher() {
		return env -> {                 
			GraphQLRoles.require(env, "getPickupLocationsDataFetcher", GraphQLRoles.STAFF);

			String agency = env.getArgument("forAgency");
    
			return Mono.from(postgresFunctionalSettingRepository.findByName(FunctionalSettingType.PICKUP_ANYWHERE))
      .flatMap(pua -> {
        if (FunctionalSetting.isEnabled(pua)) {
          return Flux.from(postgresLocationRepository.getSortedPickupLocations(agency)).collectList();
        } else {
          return Flux.from(postgresLocationRepository.getPickupLocationsByAgencyCode(agency)).collectList();
        }
      })
      .switchIfEmpty(Mono.defer(() ->
        Flux.from(postgresLocationRepository.getSortedPickupLocations(agency)).collectList()
      ))
      .toFuture();  // Convert the Mono<List<Location>> to CompletableFuture<List<Location>>
		};
	}

	public DataFetcher<CompletableFuture<Page<Library>>> getLibrariesDataFetcher() {
		return env -> {
			GraphQLRoles.require(env, "getLibrariesDataFetcher", GraphQLRoles.STAFF);

			Integer pageno = env.getArgument("pageno");
			Integer pagesize = env.getArgument("pagesize");
			String query = env.getArgument("query");
			String order = env.getArgument("order");
			String direction = env.getArgument("orderBy");

			if (pageno == null) pageno = Integer.valueOf(0);
			if (pagesize == null) pagesize = Integer.valueOf(10);
			if (order == null) order = "fullName";
			if (direction == null) direction = "ASC";

			Sort.Order.Direction orderBy = Sort.Order.Direction.valueOf(direction);

			log.debug("LibrariesDataFetcher::get({},{},{})", pageno, pagesize, query);
			Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue()).order(order, orderBy);

			if ((query != null) && (query.length() > 0)) {
				var spec = qs.evaluate(query, Library.class);
				return Mono.from(postgresLibraryRepository.findAll(spec, pageable)).toFuture();
			}
			return Mono.from(postgresLibraryRepository.findAll(pageable)).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<DataHostLms>> getHostLmsForAgencyDataFetcher() {
		return env -> {
			Agency a = (Agency) env.getSource();
			if (a.getHostLms() != null) {
				UUID hostSystemUUID = a.getHostLms().getId();
				return Mono.from(hostLmsRepository.findById(hostSystemUUID)).toFuture();
			} else {
				Mono<DataHostLms> r = Mono.empty();
				return r.toFuture();
			}
		};
	}


	/**
	 * A Host LMS client configuration, but only to callers entitled to it.
	 * <p>
	 * The config holds API keys, secrets and staff passwords. The libraries query is
	 * called with an empty filter to populate filter dropdowns, and it selects this
	 * field - so every authenticated user's browser was receiving every consortium
	 * member's ILS credentials to render a list of library names. DCB Admin for
	 * Libraries takes care to mask a library's own credentials behind a reveal control;
	 * that is beside the point when everyone else's arrive in the same payload.
	 * <p>
	 * Consortium staff keep full visibility - they administer these systems. A library
	 * user sees the configuration of the Host LMS their own agency sits on, which is
	 * the one the service page is built to show them, and nothing else. Redacted means
	 * absent rather than blanked: a partial object invites a reader to trust the fields
	 * that survived.
	 */
	public DataFetcher<CompletableFuture<Map<String, Object>>> getHostLmsClientConfigDataFetcher() {
		return HostLmsFieldScope.visibleToItsAdministrators(agencyScopeResolver,
			hostLms -> Mono.justOrEmpty(hostLms.getClientConfig()), Map.of());
	}

	// The last ping names another library's institution, permissions and failures, so it is
	// scoped exactly as clientConfig is. One read per visible row: a page holds at most the
	// consortium's Host LMS records, which number tens
	public DataFetcher<CompletableFuture<Map<String, Object>>> getHostLmsLastPingDataFetcher() {
		return HostLmsFieldScope.visibleToItsAdministrators(agencyScopeResolver,
			hostLms -> hostLmsPingService.lastPingOf(hostLms.getCode()), Map.of());
	}

	/**
	 * The library a patron identity was resolved to.
	 * <p>
	 * Fetched by id rather than returned off the identity because Micronaut Data
	 * materialises the relation with only its identifier populated - handing that back
	 * gives a caller an agency whose code is null.
	 * <p>
	 * Exposed so callers stop deriving the borrowing library from the patron's Host
	 * LMS. Asking which agencies sit on a system and taking the first works by accident
	 * on a dedicated system and is wrong on every shared one.
	 */
	public DataFetcher<CompletableFuture<DataHostLms>> getHostLmsForPatronIdentityDataFetcher() {
		return env -> {
			final PatronIdentity identity = env.getSource();

			final var hostLmsId = getValueOrNull(identity, PatronIdentity::getHostLms, DataHostLms::getId);

			return hostLmsId == null
				? CompletableFuture.completedFuture(null)
				: Mono.from(hostLmsRepository.findById(hostLmsId)).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<DataAgency>> getResolvedAgencyForPatronIdentityDataFetcher() {
		return env -> {
			final PatronIdentity identity = env.getSource();

			final var agencyId = getValueOrNull(identity, PatronIdentity::getResolvedAgency,
				DataAgency::getId);

			return agencyId == null
				? CompletableFuture.completedFuture(null)
				: Mono.from(postgresAgencyRepository.findById(agencyId)).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<DataAgency>> getAgencyForLibraryDataFetcher() {
		return env -> {
			Library l = (Library) env.getSource();
			if (l.getAgencyCode() != null) {
				String agencyCode = l.getAgencyCode();
				return Mono.from(postgresAgencyRepository.findOneByCode(agencyCode)).toFuture();
			} else {
				log.debug("Agency code not available.");
				Mono<DataAgency> r = Mono.empty();
				return r.toFuture();
			}
		};
	}

// Fetcher to get a second Host LMS for Libraries that have one.
	// This is done by navigating the context hierarchy of the first Host LMS (on the agency) to get the code
	// for the second Host LMS, which we then return, if present. If not this just returns empty.
	public DataFetcher<CompletableFuture<DataHostLms>> getSecondHostLmsForLibraryDataFetcher() {
		return env -> {
			Library l = (Library) env.getSource();
			if (l.getAgencyCode() != null) {
				String agencyCode = l.getAgencyCode();
				return Mono.from(postgresAgencyRepository.findOneByCode(agencyCode))
					.flatMap(agency -> {
						if (agency != null) {
							DataHostLms h = agency.getHostLms();
							if (h != null) {
								return Mono.from(hostLmsRepository.findById(h.getId()))
									.flatMap(hostLms -> {
										ArrayList roles = (ArrayList) hostLms.getClientConfig().get("roles");
										ArrayList context = (ArrayList) hostLms.getClientConfig().get("contextHierarchy");
										// we shouldn't be trying to look up if roles is not there or isn't bigger than 2 - this indicates no second Host LMS present
										if (context !=null && !context.isEmpty())
										{
											String hostLmsCode = (String) context.get(1);
											if (roles != null && roles.size() < 2) {
												return Mono.from(hostLmsRepository.findByCode(hostLmsCode));
											}
										}
										return Mono.empty();
									});
							}
						}
						return Mono.empty(); // Return empty Mono here if no second Host LMS is found.
					}).toFuture();
			} else {
				return CompletableFuture.completedFuture(null);
			}
		};
	}

	public DataFetcher<CompletableFuture<Page<LibraryGroup>>> getLibraryGroupsDataFetcher() {
		return env -> {
			GraphQLRoles.require(env, "getLibraryGroupsDataFetcher", GraphQLRoles.STAFF);

			Integer pageno = env.getArgument("pageno");
			Integer pagesize = env.getArgument("pagesize");
			String query = env.getArgument("query");
			String order = env.getArgument("order");
			String direction = env.getArgument("orderBy");

			if ( pageno == null ) pageno = Integer.valueOf(0);
			if ( pagesize == null ) pagesize = Integer.valueOf(10);
			if ( order == null ) order = "name";
			if ( direction == null ) direction = "ASC";

			Sort.Order.Direction orderBy =  Sort.Order.Direction.valueOf(direction);

			Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue()).order(order, orderBy);

			if ((query != null) && (query.length() > 0)) {
				var spec = qs.evaluate(query, LibraryGroup.class);
				return Mono.from(postgresLibraryGroupRepository.findAll(spec, pageable)).toFuture();
			}

			return Mono.from(postgresLibraryGroupRepository.findAll(pageable)).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<List<LibraryGroupMember>>> getLibraryGroupMembersDataFetcher() {
		return env -> {
			log.debug("getLibraryGroupMembersDataFetcher args={}/ctx={}/root={}/src={}", env.getArguments(), env.getGraphQlContext(), env.getRoot(), env.getSource());
			return Flux.from(libraryGroupMemberRepository.findByLibraryGroup(env.getSource())).collectList().toFuture();
		};
	}

	public DataFetcher<CompletableFuture<List<LibraryGroupMember>>> getLibraryGroupMembersByLibraryDataFetcher() {
		return env -> {
			log.debug("getLibraryGroupMembersDataFetcher args={}/ctx={}/root={}/src={}", env.getArguments(), env.getGraphQlContext(), env.getRoot(), env.getSource());
			return Flux.from(libraryGroupMemberRepository.findByLibrary(env.getSource())).collectList().toFuture();
		};
	}

	public DataFetcher<CompletableFuture<Library>> getLibraryForGroupMemberDataFetcher() {
		return env -> {
			LibraryGroupMember lgm = (LibraryGroupMember) env.getSource();
			return Mono.from(libraryGroupMemberRepository.findLibraryById(lgm.getId())).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<LibraryGroup>> getGroupForGroupMemberDataFetcher() {
		return env -> {
			LibraryGroupMember lgm = (LibraryGroupMember) env.getSource();
			return Mono.from(libraryGroupMemberRepository.findLibraryGroupById(lgm.getId())).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<LibraryGroupMember>> getAllLibraryGroupMembers() {
			return env -> {
				GraphQLRoles.require(env, "getAllLibraryGroupMembers", GraphQLRoles.STAFF);

				log.debug("Fetching the group members for a given library.");
				return Mono.from(postgresLibraryGroupMemberRepository.findAll()).toFuture();
			};
		}

	public DataFetcher<CompletableFuture<Page<Consortium>>> getConsortiaDataFetcher() {
		return env -> {
			// /graphql is behind isAuthenticated() and nothing more, so without this any
			// principal the realm issues a token to reaches this fetcher - including
			// DISCOVERY_SERVICE, which is held by discovery BACKENDS that may be third
			// party. A Consortium carries `contacts`, named people with email addresses,
			// plus the operational lastEditedBy/reason/changeReferenceUrl trail. None of
			// that is patron-facing: the brand a discovery app legitimately needs is
			// served anonymously, and in a bounded shape, by /discovery/consortium.
			GraphQLRoles.require(env, "getConsortiaDataFetcher", GraphQLRoles.ADMINISTRATIVE);

			Integer pageno = env.getArgument("pageno");
			Integer pagesize = env.getArgument("pagesize");
			String query = env.getArgument("query");
			String order = env.getArgument("order");
			String direction = env.getArgument("orderBy");

			if (pageno == null) pageno = Integer.valueOf(0);
			if (pagesize == null) pagesize = Integer.valueOf(10);
			if (order == null) order = "name";
			if (direction == null) direction = "ASC";

			Sort.Order.Direction orderBy = Sort.Order.Direction.valueOf(direction);

			log.debug("ConsortiaDataFetcher::get({},{},{})", pageno, pagesize, query);
			Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue()).order(order, orderBy);

			if ((query != null) && (query.length() > 0)) {
				var spec = qs.evaluate(query, Consortium.class);
				return Mono.from(postgresConsortiumRepository.findAll(spec, pageable)).toFuture();
			}

			return Mono.from(postgresConsortiumRepository.findAll(pageable)).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<Consortium>> getConsortiumForLibraryGroupDataFetcher() {
		return env -> {
			log.debug("Fetching the consortium for a given library group.");
			return Mono.from(postgresConsortiumRepository.findOneByLibraryGroup(env.getSource())).toFuture();
		};


	}

		public DataFetcher<CompletableFuture<List<Person>>> getContactsForLibraryDataFetcher() {
		return env -> {
			log.debug("Fetching the contacts for a given library."+env.getSource());

			return Flux.from(postgresLibraryContactRepository.findByLibrary(env.getSource()))
				.doOnNext(libraryContact -> {
					log.debug("LibraryContact: {}", libraryContact);
				})
				.flatMap(libraryContact -> {
					return Mono.from(postgresPersonRepository.findById(libraryContact.getPerson().getId()))
						.doOnNext(person -> {
							log.debug("Person: {}", person);
						});
				})
				.distinct() // Only return unique Person objects
				.collectList()
				.toFuture();
		};
	}

	public DataFetcher<CompletableFuture<List<Person>>> getContactsForConsortiumDataFetcher() {
		return env -> {
			log.debug("Fetching the contacts for a given consortium."+env.getSource());

			return Flux.from(postgresConsortiumContactRepository.findByConsortium(env.getSource()))
				.doOnNext(consortiumContact -> {
					log.debug("ConsortiumContact: {}", consortiumContact);
				})
				.flatMap(consortiumContact -> {
					return Mono.from(postgresPersonRepository.findById(consortiumContact.getPerson().getId()))
						.doOnNext(person -> {
							log.debug("Person: {}", person);
						});
				})
				.distinct() // Only return unique Person objects
				.collectList()
				.toFuture();
		};
	}

	public DataFetcher<CompletableFuture<Role>> getRoleForPersonDataFetcher() {
		return env -> {
			log.debug("Fetching the role for a given person."+env.getSource());
			Person envPerson = (Person) env.getSource();
			UUID personId = envPerson.getId();

			return Mono.from(postgresPersonRepository.findById(personId))
				.doOnNext(person -> {
					log.debug("Person: {}", person);
				})
				.flatMap(person -> {
					return Mono.from(postgresRoleRepository.findById(person.getRole().getId()))
						.doOnNext(role -> {
							log.debug("Role: {} with name {}", role, role.getName());
						});
				})
				.toFuture();
		};
	}

	public DataFetcher<CompletableFuture<Page<Role>>> getRolesDataFetcher() {
		return env -> {
			GraphQLRoles.require(env, "getRolesDataFetcher", GraphQLRoles.STAFF);

			Integer pageno = env.getArgument("pageno");
			Integer pagesize = env.getArgument("pagesize");
			String query = env.getArgument("query");
			String order = env.getArgument("order");
			String direction = env.getArgument("orderBy");

			if (pageno == null) pageno = Integer.valueOf(0);
			if (pagesize == null) pagesize = Integer.valueOf(10);
			if (order == null) order = "name";
			if (direction == null) direction = "ASC";

			Sort.Order.Direction orderBy = Sort.Order.Direction.valueOf(direction);

			log.debug("RoleDataFetcher::get({},{},{})", pageno, pagesize, query);
			Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue()).order(order, orderBy);

			if ((query != null) && (query.length() > 0)) {
				var spec = qs.evaluate(query, Role.class);
				return Mono.from(postgresRoleRepository.findAll(spec, pageable)).toFuture();
			}

			return Mono.from(postgresRoleRepository.findAll(pageable)).toFuture();
		};
	}

	public DataFetcher<CompletableFuture<List<FunctionalSetting>>> getFunctionalSettingsForConsortiumDataFetcher() {
		return env -> {
			log.debug("Fetching the contacts for a given consortium."+env.getSource());

			return Flux.from(postgresConsortiumFunctionalSettingRepository.findByConsortium(env.getSource()))
				.doOnNext(consortiumFunctionalSetting -> {
					log.debug("FunctionalSetting: {}", consortiumFunctionalSetting);
				})
				.flatMap(consortiumFunctionalSetting -> {
					return Mono.from(postgresFunctionalSettingRepository.findById(consortiumFunctionalSetting.getFunctionalSetting().getId()))
						.doOnNext(functionalSetting -> {
							log.debug("Functional Setting: {}", functionalSetting);
						});
				})
				.distinct() // Only return unique Functional Setting objects
				.collectList()
				.toFuture();
		};
	}
	public DataFetcher<CompletableFuture<Page<FunctionalSetting>>> getFunctionalSettingsDataFetcher() {
		return env -> {
			GraphQLRoles.require(env, "getFunctionalSettingsDataFetcher", GraphQLRoles.STAFF);

			Integer pageno = env.getArgument("pageno");
			Integer pagesize = env.getArgument("pagesize");
			String query = env.getArgument("query");
			String order = env.getArgument("order");
			String direction = env.getArgument("orderBy");

			if (pageno == null) pageno = Integer.valueOf(0);
			if (pagesize == null) pagesize = Integer.valueOf(10);
			if (order == null) order = "name";
			if (direction == null) direction = "ASC";

			Sort.Order.Direction orderBy = Sort.Order.Direction.valueOf(direction);

			log.debug("FunctionalSettingDataFetcher::get({},{},{})", pageno, pagesize, query);
			Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue()).order(order, orderBy);

			if ((query != null) && (query.length() > 0)) {
				var spec = qs.evaluate(query, FunctionalSetting.class);
				return Mono.from(postgresFunctionalSettingRepository.findAll(spec, pageable)).toFuture();
			}

			return Mono.from(postgresFunctionalSettingRepository.findAll(pageable)).toFuture();
		};
	}
	public DataFetcher<CompletableFuture<Page<Alarm>>> getAlarmsDataFetcher() {
		return env -> {
			GraphQLRoles.require(env, "getAlarmsDataFetcher", GraphQLRoles.STAFF);

			Integer pageno = env.getArgument("pageno");
			Integer pagesize = env.getArgument("pagesize");
			String query = env.getArgument("query");
			String order = env.getArgument("order");
			String direction = env.getArgument("orderBy");

			if (pageno == null) pageno = Integer.valueOf(0);
			if (pagesize == null) pagesize = Integer.valueOf(10);
			if (order == null) order = "name";
			if (direction == null) direction = "ASC";

			Sort.Order.Direction orderBy = Sort.Order.Direction.valueOf(direction);

			log.debug("AlarmDataFetcher::get({},{},{})", pageno, pagesize, query);
			Pageable pageable = Pageable.from(pageno.intValue(), pagesize.intValue()).order(order, orderBy);

			if ((query != null) && (query.length() > 0)) {
				var spec = qs.evaluate(query, Alarm.class);
				return Mono.from(postgresAlarmRepository.findAll(spec, pageable)).toFuture();
			}

			return Mono.from(postgresAlarmRepository.findAll(pageable)).toFuture();
		};
	}

	private <T> List<T> sanitizeList(List<T> list) {
		return (list != null && list.isEmpty()) ? null : list;
	}

	public DataFetcher<CompletableFuture<List<DailyPatronRequestStat>>> getPatronRequestStatsDataFetcher() {
		return env -> {
			GraphQLRoles.require(env, "getPatronRequestStatsDataFetcher", GraphQLRoles.STAFF);

			// Handles date ranges, statuses, supplier codes, borrower codes etc
			String startDateStr = env.getArgument("startDate");
			String endDateStr = env.getArgument("endDate");

			Instant startDate = startDateStr != null ? Instant.parse(startDateStr) : null;
			Instant endDate = endDateStr != null ? Instant.parse(endDateStr) : null;

			List<String> borrowerCodes = sanitizeList(env.getArgument("borrowerCodes"));
			List<String> pickupCodes = sanitizeList(env.getArgument("pickupCodes"));
			List<String> statusCodes = sanitizeList(env.getArgument("statusCodes"));
			List<String> supplierCodes = sanitizeList(env.getArgument("supplierCodes"));

			String bibClusterIdStr = env.getArgument("bibClusterId");
			UUID bibClusterId = bibClusterIdStr != null ? UUID.fromString(bibClusterIdStr) : null;

			if (supplierCodes != null) {
				return Flux.from(postgresPatronRequestRepository.findDailySupplierStats(
						startDate, endDate, supplierCodes, borrowerCodes, pickupCodes, statusCodes, bibClusterId
					))
					.collectList()
					.toFuture();
			} else {
				// No supplier codes, no joins
				return Flux.from(postgresPatronRequestRepository.findDailyBorrowerStats(
						startDate, endDate, borrowerCodes, pickupCodes, statusCodes, bibClusterId
					))
					.collectList()
					.toFuture();
			}
		};
	}
}
