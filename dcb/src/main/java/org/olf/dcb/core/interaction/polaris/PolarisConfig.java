package org.olf.dcb.core.interaction.polaris;

import org.olf.dcb.core.interaction.VirtualPatronEmail;

import java.time.Duration;
import java.util.Optional;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import org.olf.dcb.core.interaction.polaris.exceptions.PolarisConfigurationException;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.micronaut.serde.annotation.Serdeable;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;
import lombok.NoArgsConstructor;

@Data
@Builder
@Serdeable
@NoArgsConstructor
@AllArgsConstructor
public class PolarisConfig {
	// No default-agency-code here on purpose. Polaris reads it, but through
	// HostLmsClient.getDefaultAgencyCode against the raw client config - which is also
	// where the shared-system guard lives. A second binding of the same key here was
	// never read and would only invite someone to use the unguarded one.
	@JsonProperty("roles")
	private List<String> roles;
	// RenewalBlockingHolds: item (the default), title, title-unfilled or title-per-copy
	@JsonProperty("renewal-blocking-holds")
	private String renewalBlockingHolds;
	// A whole number or its text: read through RenewalBlockingHolds.titleHoldsPerCopyFrom
	@JsonProperty("renewal-blocking-title-holds-per-copy")
	private Object renewalBlockingTitleHoldsPerCopy;
	// A list of status names: read through RenewalBlockingHolds.copyStatusesFrom
	@JsonProperty("renewal-blocking-copy-statuses")
	private Object renewalBlockingCopyStatuses;
	@JsonProperty("ingest")
	private Boolean ingest;
	@JsonProperty("base-url")
	private Object baseUrl;
	@JsonProperty("base-url-application-services")
	private String overrideBaseUrl;
	@JsonProperty("page-size")
	private Integer pageSize;
	@JsonProperty("staff-username")
	private String staffUsername;
	@ToString.Exclude
	@JsonProperty("staff-password")
	private String staffPassword;
	@JsonProperty("domain-id")
	private String domainId;
	@JsonProperty("access-id")
	private String accessId;
	@ToString.Exclude
	@JsonProperty("access-key")
	private String accessKey;
	@JsonProperty("logon-branch-id")
	private Object logonBranchId;
	@JsonProperty("virtual-patron-branch-id")
	private Object virtualPatronBranchId;
	@JsonProperty("logon-user-id")
	private Object logonUserId;
	@JsonProperty("contextHierarchy")
	private List<String> contextHierarchy;
	@JsonProperty("borrower-lending-flow")
	private String borrowerLendingFlow;
	@JsonProperty("hold-fetching-delay")
	private Integer holdFetchingDelay;
	@JsonProperty(VirtualPatronEmail.SETTING)
	private String virtualPatronEmail;
	@JsonProperty("hold-fetching-max-retry")
	private Integer holdFetchingMaxRetry;
	/**
	 * Ceiling on how long a Polaris staff auth token may be reused.
	 *
	 * The TTL itself is derived from the token's own AuthExpDate; this bounds it. A live run
	 * against a production Polaris on 2026-08-19 established the format as Microsoft JSON
	 * (/Date(1787240106747-0500)/) and the granted lifetime as 24 hours - far longer than we want
	 * to hold a credential, hence the ceiling. Where the expiry is absent or unparseable this
	 * value is used directly, so it doubles as the fallback. Set to 0 to disable caching and
	 * authenticate on every request.
	 */
	@JsonProperty("token-cache-ttl-seconds")
	private Integer tokenCacheTtlSeconds;
	/**
	 * Seconds this Polaris has to send a whole response, harvest pages included. Absent, the only
	 * limit is PolarisClientConfig's read timeout, shared by every Polaris, which this cannot raise.
	 */
	@JsonProperty("response-timeout-seconds")
	private Integer responseTimeoutSeconds;
	public Optional<Duration> getResponseTimeout() {
		return Optional.ofNullable(responseTimeoutSeconds)
			.filter(seconds -> seconds > 0)
			.map(Duration::ofSeconds);
	}
	@JsonProperty("papi")
	private PapiConfig papi;
	@JsonProperty("services")
	private ServicesConfig services;
	@JsonProperty("item")
	private ItemConfig item;

	/**
	 * if present, this list is used to provide inferences from shelving location to requestability.
	 * Some shelves are "Reference only" some can be "Local Patron Only" etc.
	 */
	@JsonProperty(SHELF_LOCATION_POLICY_MAP)
	private Map<String,String> shelfLocationPolicyMap;

	public static final String SHELF_LOCATION_POLICY_MAP = "shelfLocationPolicyMap";

	/**
	 * Minutes to rewind the harvest watermark by when the delta window rolls forward.
	 * Covers records modified during an id walk and clock skew between DCB and Polaris.
	 * Every minute configured here is re-harvested on EVERY cycle, and the source record import
	 * job runs on a two minute fixed delay - so keep this tight. Default 15.
	 */
	@JsonProperty("harvest-watermark-overlap-minutes")
	private Integer harvestWatermarkOverlapMinutes;
	public Duration getHarvestWatermarkOverlap() {
		return Duration.ofMinutes(valueWithDefault(harvestWatermarkOverlapMinutes, Integer.class,
			DEFAULT_HARVEST_WATERMARK_OVERLAP_MINUTES));
	}

	/**
	 * Handling of the "double delete" policy
	 * If enabled then we can "hard delete" records such as virtual items
	 * Otherwise default to the "soft delete" approach to records
	 */
	/**
	 * Whether a lender checkout Polaris refuses for a patron block (PAPI -6101) is retried with the
	 * block overridden, when no stored block on the virtual patron was placed by a person. The item is
	 * already with the borrowing patron by then, so a refusal only leaves the lender's copy showing
	 * Transferred. Default true.
	 */
	@JsonProperty("override-blocks-at-checkout")
	private Boolean overrideBlocksAtCheckout;
	public boolean isOverrideBlocksAtCheckout() {
		return valueWithDefault(overrideBlocksAtCheckout, Boolean.class, true);
	}

	@JsonProperty("enableDoubleDelete")
	private Boolean enableDoubleDelete;
	public Boolean isDoubleDeleteEnabled() { return valueWithDefault(enableDoubleDelete, Boolean.class, false); }

	public String getBaseUrl() {

		return requiredValue("Base Url", this.baseUrl, String.class);
	}

	public Integer getLogonBranchId() {

		return requiredValue("Logon Branch ID", this.logonBranchId, Integer.class);
	}

	public Integer getLogonUserId() {

		return requiredValue("Logon User ID", this.logonUserId, Integer.class);
	}

	public String getPapiVersion() {

		final var value = getNestedProperty(getPapi(), PapiConfig::getPapiVersion);

		return valueWithDefault(value, String.class, "v1");
	}

	public String getPapiLangId() {

		final var value = getNestedProperty(getPapi(), PapiConfig::getLangId);

		return valueWithDefault(value, String.class, "1033");
	}

	public String getPapiAppId() {

		final var value = getNestedProperty(getPapi(), PapiConfig::getAppId);

		return valueWithDefault(value, String.class, "100");
	}

	public String getPapiOrgId() {

		final var value = getNestedProperty(getPapi(), PapiConfig::getOrgId);

		return valueWithDefault(value, String.class, "1");
	}

	public static final String DEFAULT_PATRON_BARCODE_PREFIX = "DCB-";
	public static final int DEFAULT_HOLD_FETCHING_DELAY = 5;
	public static final int DEFAULT_HOLD_FETCHING_MAX_RETRY = 10;
	public static final int DEFAULT_HARVEST_WATERMARK_OVERLAP_MINUTES = 15;

	public String getPatronBarcodePrefix(String defaultValue) {

		final var value = getNestedProperty(getServices(), ServicesConfig::getPatronBarcodePrefix);

		return valueWithDefault(value, String.class, defaultValue);
	}

	public String getServicesVersion() {

		final var value = getNestedProperty(getServices(), ServicesConfig::getServicesVersion);

		return valueWithDefault(value, String.class, "v1");
	}

	public String getServicesLanguage() {

		final var value = getNestedProperty(getServices(), ServicesConfig::getLanguage);

		return valueWithDefault(value, String.class, "eng");
	}

	public String getServicesProductId() {

		final var value = getNestedProperty(getServices(), ServicesConfig::getProductId);

		return valueWithDefault(value, String.class, "19");
	}

	public String getServicesSiteDomain() {

		final var value = getNestedProperty(getServices(), ServicesConfig::getSiteDomain);

		return valueWithDefault(value, String.class, "polaris");
	}

	public String getServicesOrganisationId() {

		final var value = getNestedProperty(getServices(), ServicesConfig::getOrganisationId);

		return requiredValue("Services Organisation Id", value, String.class);
	}

	public Integer getServicesWorkstationId() {

		final var value = getNestedProperty(getServices(), ServicesConfig::getWorkstationId);

		return valueWithDefault(value, Integer.class, 1);
	}

	public Integer getItemRenewalLimit() {

		final var value = getNestedProperty(getItem(), ItemConfig::getRenewalLimit);

		return requiredValue("Item Renewal Limit", value, Integer.class);
	}

	public Integer getItemFindCodeId() {

		final var value = getNestedProperty(getItem(), ItemConfig::getFineCodeId);

		return requiredValue("Item Fine Code ID", value, Integer.class);
	}

	public Integer getItemHistoryActionId() {

		final var value = getNestedProperty(getItem(), ItemConfig::getHistoryActionId);

		return requiredValue("Item History Action ID", value, Integer.class);
	}

	public Integer getItemLoanPeriodCodeId() {

		final var value = getNestedProperty(getItem(), ItemConfig::getLoanPeriodCodeId);

		return requiredValue("Item Loan Period Code ID", value, Integer.class);
	}

	public Integer getItemAvLoanPeriodCodeId() {

		final var value = getNestedProperty(getItem(), ItemConfig::getAvLoanPeriodCodeId);

		return requiredValue("Item AV Loan Period Code ID", value, Integer.class);
	}

	public Integer getItemShelvingSchemeId() {

		final var value = getNestedProperty(getItem(), ItemConfig::getShelvingSchemeId);

		return requiredValue("Item Shelving Scheme ID", value, Integer.class);
	}

	public String getItemBarcodePrefix() {

		final var value = getNestedProperty(getItem(), ItemConfig::getBarcodePrefix);

		return optionalValue(value, String.class);
	}

	public Integer getIllLocationId() {

		final var value = getNestedProperty(getItem(), ItemConfig::getIllLocationId);

		return requiredValue("Ill Location ID", value, Integer.class);
	}

	/**
	 * The branch a virtual patron is registered at. Polaris validates the patron code against this
	 * branch (error -3612 "PatronCodeID does not exist for patron's branch" when it does not match),
	 * so it must be a branch where the DCB patron types are defined. Defaults to the ILL location -
	 * the branch DCB already uses for patron defaults and checkout logon, and where the DCB patron
	 * types are configured. Override only when a deployment defines its DCB patron types at a
	 * different branch.
	 */
	public Integer getVirtualPatronBranchId() {

		return valueWithDefault(this.virtualPatronBranchId, Integer.class, getIllLocationId());
	}

	public Integer getHoldFetchingDelay(Integer defaultDelay) {

		return valueWithDefault(this.holdFetchingDelay, Integer.class, defaultDelay);
	}

	public Integer getMaxHoldFetchingRetry(Integer defaultMaxRetry) {

		return valueWithDefault(this.holdFetchingMaxRetry, Integer.class, defaultMaxRetry);
	}

	public Duration getTokenCacheMaxTtl() {

		return Duration.ofSeconds(valueWithDefault(this.tokenCacheTtlSeconds, Integer.class, 3600));
	}

	/**
	 * Legacy (shelf location description) or LocationId (the DCB-1675 Location mapping). Legacy
	 * whenever the item config or the value is absent.
	 */
	public String getItemAgencyResolutionMethod() {
		final var value = getNestedProperty(getItem(), ItemConfig::getItemAgencyResolutionMethod);

		return value == null || value.isBlank() ? DEFAULT_ITEM_AGENCY_RESOLUTION_METHOD : value;
	}

	public static final String DEFAULT_ITEM_AGENCY_RESOLUTION_METHOD = "Legacy";

	public static final List<String> ITEM_AGENCY_RESOLUTION_METHODS = List.of("Legacy", "LocationId");

	/** The keys a request reads through a required getter that this config lacks. */
	public List<String> missingRequiredValues() {
		final var reads = new LinkedHashMap<String, Supplier<?>>();
		reads.put("base-url", this::getBaseUrl);
		reads.put("logon-branch-id", this::getLogonBranchId);
		reads.put("logon-user-id", this::getLogonUserId);
		reads.put("services.organisation-id", this::getServicesOrganisationId);
		reads.put("item.ill-location-id", this::getIllLocationId);
		reads.put("item.fine-code-id", this::getItemFindCodeId);
		reads.put("item.history-action-id", this::getItemHistoryActionId);
		reads.put("item.shelving-scheme-id", this::getItemShelvingSchemeId);
		reads.put("item.loan-period-code-id", this::getItemLoanPeriodCodeId);
		reads.put("item.av-loan-period-code-id", this::getItemAvLoanPeriodCodeId);
		reads.put("item.renewal-limit", this::getItemRenewalLimit);

		final var problems = new ArrayList<String>();
		reads.forEach((key, read) -> problemWith(key, read).ifPresent(problems::add));

		// HostLmsConfigValidator refuses any other method; one stored without it resolves as Legacy
		if (!ITEM_AGENCY_RESOLUTION_METHODS.contains(getItemAgencyResolutionMethod())) {
			problems.add("item.item-agency-resolution-method (not one of "
				+ String.join(", ", ITEM_AGENCY_RESOLUTION_METHODS) + ")");
		}

		return problems;
	}

	private static Optional<String> problemWith(String key, Supplier<?> read) {
		try {
			read.get();
			return Optional.empty();
		} catch (PolarisConfigurationException missing) {
			return Optional.of(key);
		} catch (NumberFormatException notANumber) {
			return Optional.of(key + " (not a whole number)");
		}
	}

	public Integer getItemAvRenewalLimit()
	{
		final var value = getNestedProperty(getItem(), ItemConfig::getAvRenewalLimit);

		return value != null
			? requiredValue("AV item Renewal Limit", value, Integer.class)
			: getItemRenewalLimit();
	}



	@Data
	@NoArgsConstructor
	@Serdeable
	public static class PapiConfig {
		@JsonProperty("papi-version")
		private Object papiVersion;
		@JsonProperty("lang-id")
		private Object langId;
		@JsonProperty("app-id")
		private Object appId;
		@JsonProperty("org-id")
		private Object orgId;
	}

	@Data
	@NoArgsConstructor
	@Serdeable
	public static class ServicesConfig {
		@JsonProperty("patron-barcode-prefix")
		private Object patronBarcodePrefix;
		@JsonProperty("services-version")
		private Object servicesVersion;
		@JsonProperty("language")
		private Object language;
		@JsonProperty("product-id")
		private Object productId;
		@JsonProperty("site-domain")
		private Object siteDomain;
		@JsonProperty("organisation-id")
		private Object organisationId;
		@JsonProperty("workstation-id")
		private Object workstationId;
	}

	@Data
	@Builder
	@Serdeable
	@NoArgsConstructor
	@AllArgsConstructor
	public static class ItemConfig {
		@JsonProperty("renewal-limit")
		private Object renewalLimit;
		@JsonProperty("av-renewal-limit")
		private Object avRenewalLimit;
		@JsonProperty("fine-code-id")
		private Object fineCodeId;
		@JsonProperty("history-action-id")
		private Object historyActionId;
		@JsonProperty("loan-period-code-id")
		private Object loanPeriodCodeId;
		@JsonProperty("av-loan-period-code-id")
		private Object avLoanPeriodCodeId;
		@JsonProperty("shelving-scheme-id")
		private Object shelvingSchemeId;
		@JsonProperty("barcode-prefix")
		private Object barcodePrefix;
		@JsonProperty("ill-location-id")
		private Object illLocationId;

		@JsonProperty("item-agency-resolution-method")
		private String itemAgencyResolutionMethod;
	}

	public String applicationServicesUriParameters() {
		return "/" + this.getServicesVersion() +
			"/" + this.getServicesLanguage() +
			"/" + this.getServicesProductId() +
			"/" + this.getServicesSiteDomain() +
			"/" + this.getServicesOrganisationId() +
			"/" + this.getServicesWorkstationId();
	}

	public String pAPIServiceUriParameters() {
		return "/" + this.getPapiVersion() +
			"/" + this.getPapiLangId() +
			"/" + this.getPapiAppId() +
			"/" + this.getPapiOrgId();
	}

	private <T, R> R getNestedProperty(T parent, Function<T, R> extractor) {
		return parent != null ? extractor.apply(parent) : null;
	}

	static <T> T valueWithDefault(Object value, Class<T> type, Object defval) {
		final Object r1 = optionalValue(value,type);
		return type.cast( r1 != null ? r1 : defval );
	}

	static <T> T requiredValue(String name, Object value, Class<T> type) {

		T t = getT(value, type);
		if (t != null) return t;

		throw new PolarisConfigurationException("Missing required config value: " + name);
	}

	static <T> T optionalValue(Object value, Class<T> type) {
		return getT(value, type);
	}

	private static <T> T getT(Object value, Class<T> type) {
		if (value != null) {
			if (type.isInstance(value)) {
				return type.cast(value);
			} else if (type == String.class && value instanceof Integer) {
				return type.cast(value.toString());
			} else if (type == Integer.class && value instanceof String) {
				return type.cast(Integer.valueOf((String) value));
			}
		}
		return null;
	}
}
