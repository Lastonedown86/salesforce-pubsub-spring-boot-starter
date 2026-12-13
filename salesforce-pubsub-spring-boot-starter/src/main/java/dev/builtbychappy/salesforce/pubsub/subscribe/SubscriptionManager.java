package dev.builtbychappy.salesforce.pubsub.subscribe;

import dev.builtbychappy.salesforce.pubsub.autoconfigure.SalesforcePubSubProperties;
import dev.builtbychappy.salesforce.pubsub.client.PubSubClient;
import dev.builtbychappy.salesforce.pubsub.schema.SchemaCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.stream.Collectors;

/**
 * Starts one subscription per topic once the application context is ready, and stops them before
 * the gRPC channel closes on shutdown.
 */
public class SubscriptionManager implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionManager.class);

    private final List<SalesforceEventHandler> handlers;
    private final PubSubClient client;
    private final SchemaCache schemas;
    private final SalesforcePubSubProperties.Subscribe settings;
    private final List<TopicSubscription> subscriptions = new ArrayList<>();
    private ScheduledExecutorService scheduler;
    private volatile boolean running;

    public SubscriptionManager(List<SalesforceEventHandler> handlers, PubSubClient client, SchemaCache schemas,
                               SalesforcePubSubProperties.Subscribe settings) {
        this.handlers = List.copyOf(handlers);
        this.client = client;
        this.schemas = schemas;
        this.settings = settings;
    }

    @Override
    public synchronized void start() {
        if (running) return;
        Map<String, List<SalesforceEventHandler>> byTopic = handlers.stream()
                .collect(Collectors.groupingBy(SalesforceEventHandler::topic, LinkedHashMap::new, Collectors.toList()));
        if (byTopic.isEmpty()) {
            log.info("No SalesforceEventHandler beans found; no subscriptions started");
        } else {
            scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "salesforce-pubsub-subscriptions");
                thread.setDaemon(true);
                return thread;
            });
            byTopic.forEach((topic, topicHandlers) -> {
                TopicSubscription subscription = new TopicSubscription(topic, topicHandlers, client, schemas, settings, scheduler);
                subscriptions.add(subscription);
                subscription.start();
            });
        }
        running = true;
    }

    @Override
    public synchronized void stop() {
        subscriptions.forEach(TopicSubscription::stop);
        subscriptions.clear();
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Each subscribed topic and its current state. */
    public synchronized Map<String, SubscriptionState> states() {
        Map<String, SubscriptionState> states = new LinkedHashMap<>();
        subscriptions.forEach(s -> states.put(s.topic(), s.state()));
        return states;
    }
}
