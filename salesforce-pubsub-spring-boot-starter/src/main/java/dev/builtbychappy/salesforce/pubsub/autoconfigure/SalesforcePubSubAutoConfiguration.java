package dev.builtbychappy.salesforce.pubsub.autoconfigure;

import dev.builtbychappy.salesforce.pubsub.auth.JwtBearerAuthenticator;
import dev.builtbychappy.salesforce.pubsub.auth.SalesforceAuthenticator;
import dev.builtbychappy.salesforce.pubsub.client.PubSubClient;
import dev.builtbychappy.salesforce.pubsub.publish.SalesforceEventPublisher;
import dev.builtbychappy.salesforce.pubsub.schema.SchemaCache;
import dev.builtbychappy.salesforce.pubsub.subscribe.SalesforceEventHandler;
import dev.builtbychappy.salesforce.pubsub.subscribe.SubscriptionManager;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

import java.util.concurrent.TimeUnit;

/** Wires the Pub/Sub client from {@code salesforce.pubsub.*}. Every bean can be replaced with your own. */
// By name: spring-boot-restclient is optional, and without it we use a plain RestClient.builder().
@AutoConfiguration(afterName = "org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration")
@ConditionalOnProperty(prefix = "salesforce.pubsub", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(SalesforcePubSubProperties.class)
public class SalesforcePubSubAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public SalesforceAuthenticator salesforceAuthenticator(SalesforcePubSubProperties properties,
                                                           ObjectProvider<RestClient.Builder> restClientBuilder) {
        return new JwtBearerAuthenticator(properties.getAuth(), restClientBuilder.getIfAvailable(RestClient::builder));
    }

    @Bean
    @ConditionalOnMissingBean
    public PubSubClient salesforcePubSubClient(SalesforcePubSubProperties properties, SalesforceAuthenticator authenticator) {
        SalesforcePubSubProperties.Grpc grpc = properties.getGrpc();
        ManagedChannel channel = ManagedChannelBuilder.forAddress(grpc.getHost(), grpc.getPort())
                .useTransportSecurity()
                .idleTimeout(grpc.getIdleTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .build();
        return new PubSubClient(channel, authenticator, grpc.getShutdownTimeout());
    }

    @Bean
    @ConditionalOnMissingBean
    public SchemaCache salesforceSchemaCache(PubSubClient client, SalesforcePubSubProperties properties) {
        return new SchemaCache(client, properties.getSchema().getTopicCacheTtl());
    }

    @Bean
    @ConditionalOnMissingBean
    public SalesforceEventPublisher salesforceEventPublisher(PubSubClient client, SchemaCache schemas,
                                                             SalesforcePubSubProperties properties) {
        return new SalesforceEventPublisher(client, schemas,
                properties.getPublish().getMaxAttempts(), properties.getPublish().getBackoff());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "salesforce.pubsub.subscribe", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SubscriptionManager salesforceSubscriptionManager(ObjectProvider<SalesforceEventHandler> handlers, PubSubClient client,
                                                             SchemaCache schemas, SalesforcePubSubProperties properties) {
        return new SubscriptionManager(handlers.orderedStream().toList(), client, schemas, properties.getSubscribe());
    }
}
