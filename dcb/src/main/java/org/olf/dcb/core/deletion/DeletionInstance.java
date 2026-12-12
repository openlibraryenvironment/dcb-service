package org.olf.dcb.core.deletion;

import java.lang.management.ManagementFactory;

import jakarta.inject.Singleton;

/** Which DCB instance wrote a checkpoint, for operators reading it: the JVM's pid@host. */
@Singleton
class DeletionInstance {
	private final String name = ManagementFactory.getRuntimeMXBean().getName();

	String name() {
		return name;
	}
}
