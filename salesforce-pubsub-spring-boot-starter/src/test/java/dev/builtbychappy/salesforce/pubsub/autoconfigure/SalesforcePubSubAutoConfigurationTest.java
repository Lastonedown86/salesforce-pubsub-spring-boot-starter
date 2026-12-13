package dev.builtbychappy.salesforce.pubsub.autoconfigure;

import dev.builtbychappy.salesforce.pubsub.TestKeys;
import dev.builtbychappy.salesforce.pubsub.auth.AuthStatus;
import dev.builtbychappy.salesforce.pubsub.auth.SalesforceAuthException;
import dev.builtbychappy.salesforce.pubsub.auth.SalesforceAuthenticator;
import dev.builtbychappy.salesforce.pubsub.client.PubSubClient;
import dev.builtbychappy.salesforce.pubsub.health.SalesforcePubSubHealthIndicator;
import dev.builtbychappy.salesforce.pubsub.publish.SalesforceEventPublisher;
import dev.builtbychappy.salesforce.pubsub.schema.SchemaCache;
import dev.builtbychappy.salesforce.pubsub.subscribe.SubscriptionManager;
import io.grpc.CallCredentials;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.autoconfigure.contributor.HealthContributorAutoConfiguration;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class SalesforcePubSubAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SalesforcePubSubAutoConfiguration.class,
                    SalesforcePubSubHealthAutoConfiguration.class, HealthContributorAutoConfiguration.class))
            .withPropertyValues(
                    "salesforce.pubsub.auth.client-id=connected-app-key",
                    "salesforce.pubsub.auth.username=integration@example.com",
                    "salesforce.pubsub.auth.private-key=" + TestKeys.PEM_FILE);

    @Test
    void createsTheClientPublisherAndSubscriptionsFromProperties() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(SalesforceAuthenticator.class);
            assertThat(context).hasSingleBean(PubSubClient.class);
            assertThat(context).hasSingleBean(SchemaCache.class);
            assertThat(context).hasSingleBean(SalesforceEventPublisher.class);
            assertThat(context).hasSingleBean(SubscriptionManager.class);
            assertThat(context).hasSingleBean(SalesforcePubSubHealthIndicator.class);
        });
    }

    @Test
    void bindsTheSettings() {
        runner.withPropertyValues("salesforce.pubsub.subscribe.batch-size=25",
                        "salesforce.pubsub.subscribe.initial-replay=EARLIEST",
                        "salesforce.pubsub.grpc.port=443")
                .run(context -> {
                    SalesforcePubSubProperties properties = context.getBean(SalesforcePubSubProperties.class);
                    assertThat(properties.getSubscribe().getBatchSize()).isEqualTo(25);
                    assertThat(properties.getSubscribe().getInitialReplay().name()).isEqualTo("EARLIEST");
                    assertThat(properties.getGrpc().getPort()).isEqualTo(443);
                });
    }

    @Test
    void doesNothingWhenDisabled() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SalesforcePubSubAutoConfiguration.class))
                .withPropertyValues("salesforce.pubsub.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(PubSubClient.class);
                });
    }

    @Test
    void skipsSubscriptionsWhenSubscribeIsDisabled() {
        runner.withPropertyValues("salesforce.pubsub.subscribe.enabled=false").run(context -> {
            assertThat(context).hasSingleBean(SalesforceEventPublisher.class);
            assertThat(context).doesNotHaveBean(SubscriptionManager.class);
        });
    }

    @Test
    void failsAtStartupWithTheMissingSettingNames() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SalesforcePubSubAutoConfiguration.class))
                .run(context -> assertThat(context).getFailure()
                        .rootCause()
                        .isInstanceOf(SalesforceAuthException.class)
                        .hasMessageContaining("salesforce.pubsub.auth.client-id"));
    }

    @Test
    void usesYourAuthenticatorWhenYouDefineOne() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SalesforcePubSubAutoConfiguration.class))
                .withUserConfiguration(CustomAuthenticator.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(SalesforceAuthenticator.class))
                            .isSameAs(context.getBean(CustomAuthenticator.class).authenticator);
                });
    }

    @Test
    void healthIsUpBeforeAnyLoginAndNeverLogsIn() {
        runner.run(context -> {
            HealthIndicator health = context.getBean(SalesforcePubSubHealthIndicator.class);
            assertThat(health.health().getStatus()).isEqualTo(Status.UP);
            assertThat(context.getBean(SalesforceAuthenticator.class).status()).isEqualTo(AuthStatus.NONE);
        });
    }

    @Test
    void healthCanBeTurnedOff() {
        runner.withPropertyValues("management.health.salesforcePubSub.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(SalesforcePubSubHealthIndicator.class));
    }

    @Test
    void worksWithoutActuator() {
        runner.withClassLoader(new FilteredClassLoader(HealthIndicator.class)).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(SalesforceEventPublisher.class);
            assertThat(context).doesNotHaveBean(SalesforcePubSubHealthIndicator.class);
        });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomAuthenticator {
        final SalesforceAuthenticator authenticator = new SalesforceAuthenticator() {
            @Override public CallCredentials credentials() { throw new UnsupportedOperationException(); }
            @Override public void invalidate() { }
            @Override public AuthStatus status() { return AuthStatus.NONE; }
        };

        @Bean
        SalesforceAuthenticator salesforceAuthenticator() {
            return authenticator;
        }
    }
}
