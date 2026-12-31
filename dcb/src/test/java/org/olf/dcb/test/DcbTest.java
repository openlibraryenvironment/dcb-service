package org.olf.dcb.test;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

import org.junit.jupiter.api.extension.ExtendWith;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;

// HTTP and asynchronous readers need committed fixtures. Tests that exercise transaction
// boundaries open their own transactions, as the application does.
@Retention(RetentionPolicy.RUNTIME)
@ExtendWith(PatronWorkflowCompletion.class)
@MicronautTest(transactional = false, contextBuilder = DcbTestContainerContextBuilder.class)
public @interface DcbTest {
}
