package dev.builtbychappy.salesforce.pubsub.health;

import dev.builtbychappy.salesforce.pubsub.auth.AuthStatus;
import dev.builtbychappy.salesforce.pubsub.client.PubSubClient;
import dev.builtbychappy.salesforce.pubsub.subscribe.SubscriptionManager;
import dev.builtbychappy.salesforce.pubsub.subscribe.SubscriptionState;
import io.grpc.ConnectivityState;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

import java.util.Map;

/**
 * Reports the channel, the last login and each subscription. It reads state only: a health check
 * never logs in or calls Salesforce.
 */
public class SalesforcePubSubHealthIndicator extends AbstractHealthIndicator {

    private final PubSubClient client;
    private final SubscriptionManager subscriptions;

    public SalesforcePubSubHealthIndicator(PubSubClient client, SubscriptionManager subscriptions) {
        super("Salesforce Pub/Sub health check failed");
        this.client = client;
        this.subscriptions = subscriptions;
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        ConnectivityState channel = client.channelState();
        AuthStatus auth = client.authenticator().status();
        Map<String, SubscriptionState> topics = subscriptions == null ? Map.of() : subscriptions.states();

        boolean down = channel == ConnectivityState.SHUTDOWN
                || auth.failing()
                || topics.values().stream().anyMatch(s -> s == SubscriptionState.NOT_SUBSCRIBABLE);
        builder.status(down ? org.springframework.boot.health.contributor.Status.DOWN : org.springframework.boot.health.contributor.Status.UP)
                .withDetail("channel", channel.name())
                .withDetail("subscriptions", topics);
        if (auth.lastSuccess() != null) builder.withDetail("lastLogin", auth.lastSuccess().toString());
        if (auth.failing()) builder.withDetail("loginError", auth.lastError());
    }
}
