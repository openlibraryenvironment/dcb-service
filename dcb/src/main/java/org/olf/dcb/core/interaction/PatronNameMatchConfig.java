package org.olf.dcb.core.interaction;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Context;
import io.micronaut.core.annotation.NonNull;
import jakarta.validation.constraints.NotNull;

/** How a name typed at sign-in must match the patron's name on record: {@link PatronNameMatch}. */
@Context
@ConfigurationProperties(PatronNameMatchConfig.ROOT)
public interface PatronNameMatchConfig {
	String ROOT = "dcb.patron-auth";

	// The default is in application.yml: a @Bindable default would also replace a value that does not convert
	@NotNull
	@NonNull
	PatronNameMatch.Mode getNameMatch();
}
