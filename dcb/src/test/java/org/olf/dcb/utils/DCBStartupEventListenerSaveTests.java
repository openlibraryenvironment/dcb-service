package org.olf.dcb.utils;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.olf.dcb.coordination.NodePresenceRegistry;
import org.olf.dcb.core.AppConfig;
import org.olf.dcb.core.audit.AuditContext;
import org.olf.dcb.core.audit.AuditedWrites;
import org.olf.dcb.core.interaction.sierra.SierraLmsClient;
import org.olf.dcb.core.model.config.ConfigHostLms;
import org.olf.dcb.core.svc.AlarmsService;
import org.olf.dcb.storage.GrantRepository;
import org.olf.dcb.storage.HostLmsRepository;
import org.olf.dcb.storage.StatusCodeRepository;
import org.olf.dcb.tracking.PollingConfig;

import io.micronaut.context.env.Environment;
import reactor.core.publisher.Mono;

/** A Host LMS from the configuration file is saved as the configuration file's change, and one that cannot be built or saved does not stop startup. */
class DCBStartupEventListenerSaveTests {
	private AuditedWrites auditedWrites;
	private DCBStartupEventListener listener;

	// The test instance is shared across tests (junit-platform.properties), so each test needs its own mocks
	@BeforeEach
	void createListener() {
		auditedWrites = mock(AuditedWrites.class);
		listener = new DCBStartupEventListener(mock(Environment.class),
			mock(HostLmsRepository.class), mock(StatusCodeRepository.class), mock(GrantRepository.class), List.of(),
			mock(NodePresenceRegistry.class), mock(AppConfig.class), mock(PollingConfig.class), mock(AlarmsService.class),
			auditedWrites);
	}

	@Test
	void theSaveIsRecordedAsTheConfigurationFiles() {
		when(auditedWrites.run(any(), any())).thenReturn(Mono.empty());

		listener.saveConfigHostLms(configHost());

		final var context = ArgumentCaptor.forClass(AuditContext.class);
		verify(auditedWrites).run(context.capture(), any());

		assertThat(context.getValue().system(), is("configuration file"));
		assertThat(context.getValue().reason(), is("Defined in the configuration file as hosts.config-host"));
	}

	@Test
	void aFailedSaveDoesNotStopStartup() {
		when(auditedWrites.run(any(), any())).thenReturn(Mono.error(new IllegalStateException("log unavailable")));

		assertDoesNotThrow(() -> listener.saveConfigHostLms(configHost()));
	}

	@Test
	void aHostWithNoClientSettingsDoesNotStopStartup() {
		final var host = new ConfigHostLms("no-client", "no-client");

		assertDoesNotThrow(() -> listener.saveConfigHostLms(host));
		verify(auditedWrites, never()).run(any(), any());
	}

	private static ConfigHostLms configHost() {
		final var host = new ConfigHostLms("config-host", "config-host");
		host.setType(SierraLmsClient.class);
		host.setClient(Map.of("base-url", "https://some-sierra-system"));
		return host;
	}
}
