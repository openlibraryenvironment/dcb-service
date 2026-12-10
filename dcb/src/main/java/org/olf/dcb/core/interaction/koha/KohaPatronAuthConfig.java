package org.olf.dcb.core.interaction.koha;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Context;
import io.micronaut.core.annotation.NonNull;
import jakarta.validation.constraints.NotNull;

@Context
@ConfigurationProperties("dcb.patron-auth")
public interface KohaPatronAuthConfig {
	/**
	 * Whether a Koha patron signing in by name under PREFIX may type the start of their first name, not
	 * only of their surname. WHOLE_SURNAME ignores it.
	 */
	// The default is in application.yml; any value other than true, yes, y or on converts to false
	@NotNull
	@NonNull
	Boolean getKohaAcceptsFirstName();
}
