package org.olf.dcb.core.interaction.sierra;

import org.olf.dcb.core.model.HostLms;

import io.micronaut.context.BeanContext;
import io.micronaut.http.client.HttpClient;
import jakarta.inject.Singleton;
import services.k_int.interaction.sierra.SierraApiClient;

@Singleton
public class HostLmsSierraApiClientFactory {

	private final HttpClient client;
	private final BeanContext context;
	private final SierraTokenCache tokenCache;

	public HostLmsSierraApiClientFactory(HttpClient client, BeanContext context,
		SierraTokenCache tokenCache) {

		this.client = client;
		this.context = context;
		this.tokenCache = tokenCache;
	}

	public SierraApiClient createClientFor(final HostLms hostLms) {
		return context.createBean(HostLmsSierraApiClient.class, hostLms, client, tokenCache);
	}
}
