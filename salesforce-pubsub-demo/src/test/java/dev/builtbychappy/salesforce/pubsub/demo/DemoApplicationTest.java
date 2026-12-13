package dev.builtbychappy.salesforce.pubsub.demo;

import dev.builtbychappy.salesforce.pubsub.auth.AuthStatus;
import dev.builtbychappy.salesforce.pubsub.auth.SalesforceAuthenticator;
import dev.builtbychappy.salesforce.pubsub.publish.SalesforceEventPublisher;
import io.grpc.CallCredentials;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the demo the way an application would, without connecting to Salesforce. Catches a starter that
 * compiles but loses an auto-configured bean on the application's Spring Boot version.
 */
@SpringBootTest(properties = "salesforce.pubsub.subscribe.enabled=false")
class DemoApplicationTest {

    @Test
    void startsWithThePublisherAndHealthIndicator(ApplicationContext context) {
        assertThat(context.getBeanProvider(SalesforceEventPublisher.class).getIfAvailable()).isNotNull();
        assertThat(context.containsBean("salesforcePubSubHealthIndicator")).isTrue();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class NoLogin {

        @Bean
        SalesforceAuthenticator salesforceAuthenticator() {
            return new SalesforceAuthenticator() {
                @Override public CallCredentials credentials() { throw new UnsupportedOperationException(); }
                @Override public void invalidate() { }
                @Override public AuthStatus status() { return AuthStatus.NONE; }
            };
        }
    }
}
