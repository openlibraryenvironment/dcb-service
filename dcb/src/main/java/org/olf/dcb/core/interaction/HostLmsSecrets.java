package org.olf.dcb.core.interaction;

import java.util.Locale;

import io.micronaut.core.annotation.Nullable;

/**
 * Which settings in a Host LMS's {@code clientConfig} are credentials.
 * <p>
 * A setting is a secret by its name, at any depth: one ending in {@code key}, {@code token},
 * {@code pin} or {@code pass}, or containing {@code secret} or {@code password}. That covers
 * every credential the adapters read today ({@code key}, {@code secret}, {@code apikey},
 * {@code access-key}, {@code client_secret}, {@code staff-password},
 * {@code ncip-checkin-token}, {@code virtual-patron-pin}, and {@code pass} inside
 * {@code sip2}) and none of their other settings. It decides by name rather than by adapter
 * so that a credential added to an adapter is hidden before anyone remembers to declare it.
 * <p>
 * The data change log's trigger mirrors this rule as {@code audit_is_secret_key}.
 */
public final class HostLmsSecrets {
	private HostLmsSecrets() {
	}

	public static boolean isSecret(@Nullable String settingName) {
		if (settingName == null) {
			return false;
		}

		final var name = settingName.toLowerCase(Locale.ROOT);

		return name.endsWith("key")
			|| name.endsWith("token")
			|| name.equals("pin") || name.endsWith("-pin") || name.endsWith("_pin")
			|| name.equals("pass") || name.endsWith("-pass") || name.endsWith("_pass")
			|| name.contains("secret")
			|| name.contains("password");
	}
}
