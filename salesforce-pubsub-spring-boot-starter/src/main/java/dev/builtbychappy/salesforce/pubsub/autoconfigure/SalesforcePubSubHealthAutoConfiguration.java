package dev.builtbychappy.salesforce.pubsub.autoconfigure;

import dev.builtbychappy.salesforce.pubsub.client.PubSubClient;
import dev.builtbychappy.salesforce.pubsub.health.SalesforcePubSubHealthIndicator;
import dev.builtbychappy.salesforce.pubsub.subscribe.SubscriptionManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Adds the {@code salesforcePubSub} health indicator when the application uses Actuator. Turn it off
 * with {@code management.health.salesforcePubSub.enabled=false}.
 */
@AutoConfiguration(after = SalesforcePubSubAutoConfiguration.class)
@ConditionalOnClass(HealthIndicator.class)
@ConditionalOnBean(PubSubClient.class)
@ConditionalOnEnabledHealthIndicator("salesforcePubSub")
public class SalesforcePubSubHealthAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "salesforcePubSubHealthIndicator")
    public SalesforcePubSubHealthIndicator salesforcePubSubHealthIndicator(PubSubClient client,
                                                                           ObjectProvider<SubscriptionManager> subscriptions) {
        return new SalesforcePubSubHealthIndicator(client, subscriptions.getIfAvailable());
    }
}
