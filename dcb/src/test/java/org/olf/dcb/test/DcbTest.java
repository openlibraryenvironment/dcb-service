package org.olf.dcb.test;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;

// HTTP and asynchronous readers need committed fixtures. Tests that exercise transaction
// boundaries open their own transactions, as the application does.
@Retention(RetentionPolicy.RUNTIME)
@MicronautTest(transactional = false, contextBuilder = DcbTestContainerContextBuilder.class)
public @interface DcbTest {
}
