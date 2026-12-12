package org.olf.dcb.graphql;

import graphql.GraphQL;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.TypeRuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.errors.SchemaMissingError;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.core.io.ResourceResolver;
import jakarta.inject.Singleton;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.InputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// https://github.com/graphql-java/graphql-java-extended-scalars
import graphql.scalars.ExtendedScalars;


// See : https://lifeinide.com/post/2019-04-15-micronaut-graphql-with-transaction-and-security-support/

@Factory
public class GraphQLFactory {

	private static Logger log = LoggerFactory.getLogger(GraphQLFactory.class);

	@Bean
	@Singleton
	public GraphQL graphQL(
			CreateAgencyGroupDataFetcher createAgencyGroupDataFetcher,
			AddAgencyToGroupDataFetcher addAgencyToGroupDataFetcher,
			CreateLibraryDataFetcher createLibraryDataFetcher,
			ResourceResolver resourceResolver,
			InstanceClusterDataFetcher instanceClusterDataFetcher,
			SourceBibDataFetcher sourceBibDataFetcher, AddLibraryToGroupDataFetcher addLibraryToGroupDataFetcher,
			CreateLibraryGroupDataFetcher createLibraryGroupDataFetcher,
			CreateConsortiumDataFetcher createConsortiumDataFetcher,
			UpdateAgencyParticipationStatusDataFetcher updateAgencyParticipationStatusDataFetcher,
			DeleteLibraryDataFetcher deleteLibraryDataFetcher,
			DeletionDataFetchers deletionDataFetchers,
			DeleteLocationDataFetcher deleteLocationDataFetcher, UpdateLocationDataFetcher updateLocationDataFetcher,
			UpdateLibraryDataFetcher updateLibraryDataFetcher, UpdateContactDataFetcher updateContactDataFetcher,
			UpdateReferenceValueMappingDataFetcher updateReferenceValueMappingDataFetcher,
			UpdateNumericRangeMappingDataFetcher updateNumericRangeMappingDataFetcher,
			DeleteReferenceValueMappingDataFetcher deleteReferenceValueMappingDataFetcher,
			DeleteNumericRangeMappingDataFetcher deleteNumericRangeMappingDataFetcher,
			UpdateConsortiumDataFetcher updateConsortiumDataFetcher,
			UpdateFunctionalSettingDataFetcher updateFunctionalSettingDataFetcher,
			CreateContactDataFetcher createContactDataFetcher, DeleteConsortiumDataFetcher deleteConsortiumDataFetcher,
			CreateRoleDataFetcher createRoleDataFetcher, UpdateRoleDataFetcher updateRoleDataFetcher,
			CreateFunctionalSettingDataFetcher createFunctionalSettingDataFetcher,
			AnnouncementsDataFetcher announcementsDataFetcher,
			CreateAnnouncementDataFetcher createAnnouncementDataFetcher,
			UpdateAnnouncementDataFetcher updateAnnouncementDataFetcher,
			DeleteAnnouncementDataFetcher deleteAnnouncementDataFetcher,
			CreateReferenceValueMappingDataFetcher createReferenceValueMappingDataFetcher,
			CreateLocationDataFetcher createLocationDataFetcher, CreateLibraryContactDataFetcher createLibraryContactDataFetcher,
			DeleteLibraryContactDataFetcher deleteLibraryContactDataFetcher,
			DeleteConsortiumContactDataFetcher deleteConsortiumContactDataFetcher,
			UpdateConsortialMaxLoansDataFetcher updateConsortialMaxLoansDataFetcher,
			UpdateAgencyDataFetcher updateAgencyDataFetcher,
			CreateHostLmsDataFetcher createHostLmsDataFetcher,
			UpdateHostLmsDataFetcher updateHostLmsDataFetcher,
			DataChangeLogDataFetchers dataChangeLogDataFetchers,
			LibraryUserDataFetchers libraryUserDataFetchers,
			PatronRequestNoteDataFetchers patronRequestNoteDataFetchers,
			StaffNotificationDataFetcher staffNotificationDataFetcher,
			DataFetchers dataFetchers) {

		log.debug("GraphQLFactory::graphQL");

		SchemaParser schemaParser = new SchemaParser();
		SchemaGenerator schemaGenerator = new SchemaGenerator();

		// Load the schema
		InputStream schemaDefinition = resourceResolver.getResourceAsStream("classpath:schema.graphqls")
				.orElseThrow(SchemaMissingError::new);

		// Parse the schema and merge it into a type registry
		TypeDefinitionRegistry typeRegistry = new TypeDefinitionRegistry();
		typeRegistry.merge(schemaParser.parse(new BufferedReader(new InputStreamReader(schemaDefinition))));

		log.debug("Add runtime wiring");

		RuntimeWiring runtimeWiring = RuntimeWiring.newRuntimeWiring()
				.type(TypeRuntimeWiring.newTypeWiring("Query")
						.dataFetcher("agencies", dataFetchers.getAgenciesDataFetcher())
						.dataFetcher("hostLms", dataFetchers.getHostLMSDataFetcher())
						.dataFetcher("dataChangeUndoCheck", dataChangeLogDataFetchers.dataChangeUndoCheck())
						.dataFetcher("previewDeletion", deletionDataFetchers.previewDeletion())
						.dataFetcher("deletionJob", deletionDataFetchers.deletionJob())
						.dataFetcher("deletionJobs", deletionDataFetchers.deletionJobs())
						.dataFetcher("locations", dataFetchers.getLocationsDataFetcher())
						.dataFetcher("agencyGroups", dataFetchers.getPaginatedAgencyGroupsDataFetcher())
						.dataFetcher("patronRequests", dataFetchers.getPatronRequestsDataFetcher())
						.dataFetcher("supplierRequests", dataFetchers.getSupplierRequestsDataFetcher())
						.dataFetcher("inactiveSupplierRequests", dataFetchers.getInactiveSupplierRequestsDataFetcher())
						.dataFetcher("instanceClusters", instanceClusterDataFetcher)
						.dataFetcher("sourceBibs", sourceBibDataFetcher)
						.dataFetcher("processStates", dataFetchers.getProcessStateDataFetcher())
						.dataFetcher("audits", dataFetchers.getAuditsDataFetcher())
						.dataFetcher("announcements", announcementsDataFetcher)
						.dataFetcher("patronIdentities", dataFetchers.getPatronIdentitiesDataFetcher())
						.dataFetcher("numericRangeMappings", dataFetchers.getNumericRangeMappingsDataFetcher())
						.dataFetcher("referenceValueMappings", dataFetchers.getReferenceValueMappingsDataFetcher())
						.dataFetcher("pickupLocations", dataFetchers.getPickupLocationsDataFetcher())
						.dataFetcher("libraries", dataFetchers.getLibrariesDataFetcher())
						.dataFetcher("consortia", dataFetchers.getConsortiaDataFetcher())
						.dataFetcher("libraryGroups", dataFetchers.getLibraryGroupsDataFetcher())
						.dataFetcher("libraryGroupMembers", dataFetchers.getAllLibraryGroupMembers())
						.dataFetcher("dataChangeLog", dataFetchers.getDataChangeLogDataFetcher())
						.dataFetcher("roles", dataFetchers.getRolesDataFetcher())
						.dataFetcher("functionalSettings", dataFetchers.getFunctionalSettingsDataFetcher())
						.dataFetcher("alarms", dataFetchers.getAlarmsDataFetcher())
						.dataFetcher("patronRequestStatistics", dataFetchers.getPatronRequestStatsDataFetcher())
						.dataFetcher("libraryUsers", libraryUserDataFetchers.getLibraryUsersDataFetcher())
						.dataFetcher("libraryUserProvisioningAvailable", libraryUserDataFetchers.getProvisioningAvailableDataFetcher())
						.dataFetcher("requestTags", patronRequestNoteDataFetchers.requestTags())
						.dataFetcher("staffNotifications", staffNotificationDataFetcher)
				)
				.type("Mutation",
					typeWiring -> typeWiring
						.dataFetcher("createAgencyGroup", createAgencyGroupDataFetcher)
						.dataFetcher("addAgencyToGroup", addAgencyToGroupDataFetcher)
						.dataFetcher("createLibrary", createLibraryDataFetcher)
						.dataFetcher("createLibraryGroup", createLibraryGroupDataFetcher)
						.dataFetcher("createConsortium", createConsortiumDataFetcher)
						.dataFetcher("addLibraryToGroup", addLibraryToGroupDataFetcher)
						.dataFetcher("updateAgencyParticipationStatus", updateAgencyParticipationStatusDataFetcher)
						.dataFetcher("deleteLibrary", deleteLibraryDataFetcher)
						.dataFetcher("deleteLocation", deleteLocationDataFetcher)
						.dataFetcher("updateLocation", updateLocationDataFetcher)
						.dataFetcher("updateLibrary", updateLibraryDataFetcher)
						.dataFetcher("updatePerson", updateContactDataFetcher)
						.dataFetcher("updateReferenceValueMapping", updateReferenceValueMappingDataFetcher)
						.dataFetcher("updateNumericRangeMapping", updateNumericRangeMappingDataFetcher)
						.dataFetcher("deleteReferenceValueMapping", deleteReferenceValueMappingDataFetcher)
						.dataFetcher("deleteNumericRangeMapping", deleteNumericRangeMappingDataFetcher)
						.dataFetcher("updateConsortium", updateConsortiumDataFetcher)
						.dataFetcher("updateFunctionalSetting", updateFunctionalSettingDataFetcher)
						.dataFetcher("createContact", createContactDataFetcher)
						.dataFetcher("deleteContact", deleteConsortiumContactDataFetcher)
						.dataFetcher("deleteConsortium", deleteConsortiumDataFetcher)
						.dataFetcher("createRole", createRoleDataFetcher)
						.dataFetcher("updateRole", updateRoleDataFetcher)
						.dataFetcher("createFunctionalSetting", createFunctionalSettingDataFetcher)
						.dataFetcher("createAnnouncement", createAnnouncementDataFetcher)
						.dataFetcher("updateAnnouncement", updateAnnouncementDataFetcher)
						.dataFetcher("deleteAnnouncement", deleteAnnouncementDataFetcher)
						.dataFetcher("createReferenceValueMapping", createReferenceValueMappingDataFetcher)
						.dataFetcher("createLocation", createLocationDataFetcher)
						.dataFetcher("createLibraryContact", createLibraryContactDataFetcher)
						.dataFetcher("deleteLibraryContact", deleteLibraryContactDataFetcher)
						.dataFetcher("updateConsortialMaxLoans", updateConsortialMaxLoansDataFetcher)
						.dataFetcher("updateAgency", updateAgencyDataFetcher)
						.dataFetcher("createHostLms", createHostLmsDataFetcher)
						.dataFetcher("updateHostLms", updateHostLmsDataFetcher)
						.dataFetcher("provisionLibraryUser", libraryUserDataFetchers.provisionLibraryUserDataFetcher())
						.dataFetcher("setLibraryUserEnabled", libraryUserDataFetchers.setLibraryUserEnabledDataFetcher())
						.dataFetcher("resendLibraryUserInvite", libraryUserDataFetchers.resendLibraryUserInviteDataFetcher())
						.dataFetcher("addPatronRequestNote", patronRequestNoteDataFetchers.addPatronRequestNote())
						.dataFetcher("retractPatronRequestNote", patronRequestNoteDataFetchers.retractPatronRequestNote())
						.dataFetcher("undoDataChange", dataChangeLogDataFetchers.undoDataChange())
						.dataFetcher("purgeDataChangeLog", dataChangeLogDataFetchers.purgeDataChangeLog())
						.dataFetcher("startDeletion", deletionDataFetchers.startDeletion())
						.dataFetcher("cancelDeletion", deletionDataFetchers.cancelDeletion())
						.dataFetcher("restoreLibraryParticipation", deletionDataFetchers.restoreLibraryParticipation())
						.dataFetcher("tagPatronRequest", patronRequestNoteDataFetchers.tagPatronRequest())
						.dataFetcher("untagPatronRequest", patronRequestNoteDataFetchers.untagPatronRequest())
						.dataFetcher("createRequestTag", patronRequestNoteDataFetchers.createRequestTag())
						.dataFetcher("updateRequestTag", patronRequestNoteDataFetchers.updateRequestTag())
						.dataFetcher("deleteRequestTag", patronRequestNoteDataFetchers.deleteRequestTag())
				)
			.type("Agency",
					typeWiring -> typeWiring
						.dataFetcher("locations", dataFetchers.getAgencyLocationsDataFetcher())
						.dataFetcher("hostLms", dataFetchers.getHostLmsForAgencyDataFetcher()))
			// Credentials and another library's system state live in here, so who is asking
			// decides what comes back
			.type("HostLms",
				typeWiring -> typeWiring
					.dataFetcher("clientConfig", dataFetchers.getHostLmsClientConfigDataFetcher())
					.dataFetcher("lastPing", dataFetchers.getHostLmsLastPingDataFetcher()))
			.type("PatronIdentity",
				typeWiring -> typeWiring
					.dataFetcher("resolvedAgency", dataFetchers.getResolvedAgencyForPatronIdentityDataFetcher())
					.dataFetcher("hostLms", dataFetchers.getHostLmsForPatronIdentityDataFetcher()))
			.type("AgencyGroup",
				typeWiring -> typeWiring
					.dataFetcher("members", dataFetchers.getAgencyGroupMembersDataFetcher()))
			.type("AgencyGroupMember",
				typeWiring -> typeWiring
					.dataFetcher("agency", dataFetchers.getAgencyDataFetcherForGroupMember()))
			.type("Consortium",
				typeWiring -> typeWiring
					.dataFetcher("contacts", dataFetchers.getContactsForConsortiumDataFetcher())
					.dataFetcher("functionalSettings", dataFetchers.getFunctionalSettingsForConsortiumDataFetcher()))
			.type("ClusterRecord",
				typeWiring -> typeWiring
					.dataFetcher("members", dataFetchers.getClusterMembersDataFetcher()))
			.type("BibRecord",
				typeWiring -> typeWiring
					.dataFetcher("sourceRecord", dataFetchers.getSourceRecordForBibDataFetcher())
					.dataFetcher("matchPoints", dataFetchers.getMatchPointsForBibRecordDataFetcher()))
			.type("SupplierRequest",
				typeWiring -> typeWiring
					.dataFetcher("patronRequest", dataFetchers.getPatronRequestForSupplierRequestDataFetcher())
					.dataFetcher("virtualPatron", dataFetchers.getVPatronForSupplierRequest()))
			.type("InactiveSupplierRequest",
				typeWiring -> typeWiring
					.dataFetcher("patronRequest", dataFetchers.getPatronRequestForInactiveSupplierRequestDataFetcher()))
			.type("PatronRequest",
				typeWiring -> typeWiring
					.dataFetcher("suppliers", dataFetchers.getSupplierRequestsForPR())
					.dataFetcher("audit", dataFetchers.getAuditMessagesForPR())
					.dataFetcher("clusterRecord", dataFetchers.getClusterRecordForPR())
					.dataFetcher("bibClusterId", dataFetchers.getBibClusterIdForPR())
					.dataFetcher("requestingIdentity", dataFetchers.getPatronIdentityForPatronRequestRequest())
					.dataFetcher("notes", patronRequestNoteDataFetchers.notesOfPatronRequest())
					.dataFetcher("tags", patronRequestNoteDataFetchers.tagsOfPatronRequest())
					.dataFetcher("involvedAgencyCodes", patronRequestNoteDataFetchers.involvedAgencyCodesOfPatronRequest()))
			.type("Location",
				typeWiring -> typeWiring
					.dataFetcher("agency", dataFetchers.getAgencyForLocation())
					.dataFetcher("hostSystem", dataFetchers.getHostSystemForLocation())
					.dataFetcher("parentLocation", dataFetchers.getParentForLocation()))
			.type("Library",
				typeWiring -> typeWiring
					.dataFetcher("agency", dataFetchers.getAgencyForLibraryDataFetcher())
					.dataFetcher("secondHostLms", dataFetchers.getSecondHostLmsForLibraryDataFetcher())
					.dataFetcher("contacts", dataFetchers.getContactsForLibraryDataFetcher())
					.dataFetcher("membership", dataFetchers.getLibraryGroupMembersByLibraryDataFetcher()))
			.type("LibraryGroup",
				typeWiring -> typeWiring
					.dataFetcher("members", dataFetchers.getLibraryGroupMembersDataFetcher())
					.dataFetcher("consortium", dataFetchers.getConsortiumForLibraryGroupDataFetcher())
			)
			.type("LibraryGroupMember",
				typeWiring -> typeWiring
					.dataFetcher("library", dataFetchers.getLibraryForGroupMemberDataFetcher())
					.dataFetcher("libraryGroup", dataFetchers.getGroupForGroupMemberDataFetcher())
			)
			.type("Person",
				typeWiring -> typeWiring
					.dataFetcher("role", dataFetchers.getRoleForPersonDataFetcher()))
			.scalar(ExtendedScalars.Json)
			.build();

		// Create the executable schema.
		GraphQLSchema graphQLSchema = schemaGenerator.makeExecutableSchema(typeRegistry, runtimeWiring);

		log.debug("returning {}", graphQLSchema.toString());

		// Return the GraphQL bean.
		return GraphQL.newGraphQL(graphQLSchema)
			.instrumentation(new PerExecutionDataLoaderRegistry())
			.build();
	}
}
