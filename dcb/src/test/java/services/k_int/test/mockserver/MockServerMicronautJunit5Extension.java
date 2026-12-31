package services.k_int.test.mockserver;

import static io.micronaut.http.client.DefaultHttpClientConfiguration.PREFIX;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.mockserver.client.MockServerClient;
import org.mockserver.configuration.Configuration;
import org.mockserver.configuration.ConfigurationProperties;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.logging.MockServerLogger;
import org.mockserver.socket.tls.KeyStoreFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.runtime.server.EmbeddedServer;
import jakarta.inject.Singleton;

/**
 * Routes outbound HTTP calls through MockServer while the test class runs.
 * Requests to the embedded DCB server connect directly.
 * <p>
 * Each top level class starts a MockServer of its own, and stops it when it ends. The proxy settings are
 * made before the application context is built and restored after the class, so a class without
 * MockServer makes real calls. A {@code @Nested} class shares its enclosing class's context, whose HTTP
 * clients already route to the enclosing class's server, so it uses that server too: JUnit finds it in the
 * enclosing class's store. The server is reset as a nested class starts, so it finds it as empty as a
 * server of its own.
 */
public class MockServerMicronautJunit5Extension implements BeforeAllCallback, AfterAllCallback, ParameterResolver {
	private static final Logger log = LoggerFactory.getLogger(MockServerMicronautJunit5Extension.class);

	private static final ExtensionContext.Namespace NAMESPACE =
		ExtensionContext.Namespace.create(MockServerMicronautJunit5Extension.class);
	private static final String SERVER = "server";

	private static final Set<String> MN_PROPS = Set.of(PREFIX + ".proxy-type", PREFIX + ".proxy-address",
		PREFIX + ".proxy-port");
	private static final String SOCKS_TYPE = Proxy.Type.SOCKS.name();

	private static final Map<String, String> STASHED = new HashMap<>();
	private static SSLSocketFactory stashedSocketFactory;

	@Singleton
	static class EmbeddedServerProxyBypass implements BeanCreatedEventListener<DefaultHttpClientConfiguration> {
		private final BeanProvider<EmbeddedServer> embeddedServer;

		EmbeddedServerProxyBypass(BeanProvider<EmbeddedServer> embeddedServer) {
			this.embeddedServer = embeddedServer;
		}

		@Override
		public DefaultHttpClientConfiguration onCreated(BeanCreatedEvent<DefaultHttpClientConfiguration> event) {
			final var configuration = event.getBean();
			final var proxyAddress = configuration.getProxyAddress();
			if (configuration.getProxyType() != Proxy.Type.SOCKS || proxyAddress.isEmpty()) {
				return configuration;
			}

			final var proxy = new Proxy(Proxy.Type.SOCKS, proxyAddress.orElseThrow());
			final var fallback = configuration.getProxySelector();

			configuration.setProxySelector(new ProxySelector() {
				@Override
				public List<Proxy> select(URI target) {
					// MockServer assumes TLS for SOCKS destination ports ending in 443.
					// The embedded DCB server uses a random plain HTTP port.
					final var isEmbeddedServer = embeddedServer.find(null)
						.filter(EmbeddedServer::isRunning)
						.map(EmbeddedServer::getURI)
						.filter(server -> server.getPort() == target.getPort()
							&& server.getHost().equalsIgnoreCase(target.getHost()))
						.isPresent();

					return isEmbeddedServer ? List.of(Proxy.NO_PROXY)
						: fallback.map(selector -> selector.select(target)).orElseGet(() -> List.of(proxy));
				}

				@Override
				public void connectFailed(URI target, SocketAddress address, IOException failure) {
					fallback.ifPresent(selector -> selector.connectFailed(target, address, failure));
				}
			});

			return configuration;
		}
	}

	@Override
	public void beforeAll(ExtensionContext context) {
		if (isNested(context)) {
			server(context).reset();
			return;
		}

		MN_PROPS.forEach(key -> STASHED.put(key, System.getProperty(key)));
		stashedSocketFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
		
		var config = Configuration.configuration().maxSocketTimeoutInMillis(40_000L);
		
		HttpsURLConnection.setDefaultSSLSocketFactory(
			new KeyStoreFactory(config, new MockServerLogger()).sslContext().getSocketFactory());
		
		final var server = ClientAndServer.startClientAndServer(config);
		context.getStore(NAMESPACE).put(SERVER, server);

		final var address = "localhost:%d".formatted(server.getPort());
		log.debug("Routing Micronaut HTTP clients through MockServer at {}", address);
		System.setProperty(PREFIX + ".proxy-type", SOCKS_TYPE);
		System.setProperty(PREFIX + ".proxy-address", address);
	}

	@Override
	public void afterAll(ExtensionContext context) {
		if (isNested(context)) {
			return;
		}

		final var server = context.getStore(NAMESPACE).remove(SERVER, ClientAndServer.class);
		if (server != null) {
			server.stop();
		}

		MN_PROPS.forEach(key -> {
			final var value = STASHED.get(key);
			if (value == null) {
				System.clearProperty(key);
			}
			else {
				System.setProperty(key, value);
			}
		});
		HttpsURLConnection.setDefaultSSLSocketFactory(stashedSocketFactory);
	}

	@Override
	public boolean supportsParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
		final var type = parameterContext.getParameter().getType();
		return type == MockServerClient.class || type == ClientAndServer.class;
	}

	@Override
	public Object resolveParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
		return server(extensionContext);
	}

	// A store reads through to its parents', so a nested class or a test finds its top level class's server
	private static ClientAndServer server(ExtensionContext context) {
		return context.getStore(NAMESPACE).get(SERVER, ClientAndServer.class);
	}

	// The class's parent is another class, not the engine
	private static boolean isNested(ExtensionContext context) {
		return context.getParent().flatMap(ExtensionContext::getTestClass).isPresent();
	}
}
