package dev.builtbychappy.salesforce.pubsub.subscribe;

import com.google.protobuf.ByteString;
import com.salesforce.eventbus.protobuf.ConsumerEvent;
import com.salesforce.eventbus.protobuf.FetchRequest;
import com.salesforce.eventbus.protobuf.FetchResponse;
import com.salesforce.eventbus.protobuf.ReplayPreset;
import com.salesforce.eventbus.protobuf.TopicInfo;
import dev.builtbychappy.salesforce.pubsub.autoconfigure.SalesforcePubSubProperties;
import dev.builtbychappy.salesforce.pubsub.client.PubSubClient;
import dev.builtbychappy.salesforce.pubsub.schema.SchemaCache;
import io.grpc.Status;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.StreamObserver;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.DecoderFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * One Subscribe stream for one topic. Tracks the replay ID of the last event it saw, and after a
 * dropped stream reconnects with growing backoff and resumes right after that event.
 */
class TopicSubscription {

    private static final Logger log = LoggerFactory.getLogger(TopicSubscription.class);

    private final String topic;
    private final List<SalesforceEventHandler> handlers;
    private final PubSubClient client;
    private final SchemaCache schemas;
    private final SalesforcePubSubProperties.Subscribe settings;
    private final ScheduledExecutorService scheduler;

    private volatile ByteString lastReplayId;
    private volatile SubscriptionState state = SubscriptionState.CONNECTING;
    private volatile boolean stopped;
    private volatile StreamObserver<FetchRequest> requests;
    private volatile int generation;
    private int consecutiveFailures;

    TopicSubscription(String topic, List<SalesforceEventHandler> handlers, PubSubClient client, SchemaCache schemas,
                      SalesforcePubSubProperties.Subscribe settings, ScheduledExecutorService scheduler) {
        this.topic = topic;
        this.handlers = List.copyOf(handlers);
        this.client = client;
        this.schemas = schemas;
        this.settings = settings;
        this.scheduler = scheduler;
    }

    String topic() { return topic; }
    SubscriptionState state() { return state; }
    ByteString lastReplayId() { return lastReplayId; }

    void start() {
        scheduler.execute(this::connect);
    }

    void stop() {
        StreamObserver<FetchRequest> current;
        synchronized (this) {
            stopped = true;
            state = SubscriptionState.STOPPED;
            generation++;
            current = requests;
            requests = null;
        }
        if (current instanceof ClientCallStreamObserver<FetchRequest> call) {
            call.cancel("Application shutting down", null);
        } else if (current != null) {
            current.onCompleted();
        }
    }

    private void connect() {
        int myGeneration;
        synchronized (this) {
            if (stopped) return;
            myGeneration = ++generation;
            state = SubscriptionState.CONNECTING;
        }
        try {
            TopicInfo info = client.getTopic(topic);
            if (!info.getCanSubscribe()) {
                state = SubscriptionState.NOT_SUBSCRIBABLE;
                log.error("Salesforce says this user can't subscribe to {}; not subscribing", topic);
                return;
            }
            StreamObserver<FetchRequest> stream = client.subscribe(new Responses(myGeneration));
            synchronized (this) {
                if (stopped || myGeneration != generation) {
                    if (stream instanceof ClientCallStreamObserver<FetchRequest> call) call.cancel("superseded", null);
                    return;
                }
                requests = stream;
            }
            FetchRequest.Builder first = FetchRequest.newBuilder().setTopicName(topic).setNumRequested(settings.getBatchSize());
            ByteString resumeFrom = lastReplayId;
            if (resumeFrom != null) {
                first.setReplayPreset(ReplayPreset.CUSTOM).setReplayId(resumeFrom);
                log.info("Resubscribing to {} after replay ID {}", topic, hex(resumeFrom));
            } else {
                first.setReplayPreset(settings.getInitialReplay());
                log.info("Subscribing to {} from {}", topic, settings.getInitialReplay());
            }
            stream.onNext(first.build());
        } catch (RuntimeException e) {
            failed(myGeneration, e);
        }
    }

    private void onResponse(FetchResponse response) {
        synchronized (this) {
            consecutiveFailures = 0;
        }
        state = SubscriptionState.CONNECTED;
        for (ConsumerEvent event : response.getEventsList()) {
            SalesforceEvent decoded = decode(event);
            for (SalesforceEventHandler handler : handlers) {
                try {
                    handler.handle(decoded);
                } catch (Exception e) {
                    log.error("{} failed on {} event {} (replay ID {})", handler.getClass().getSimpleName(), topic,
                            decoded.eventId(), hex(decoded.replayId()), e);
                }
            }
            lastReplayId = event.getReplayId();
        }
        if (response.getEventsCount() == 0 && !response.getLatestReplayId().isEmpty()) {
            // Keepalive: the stream's latest position. Resuming from here skips nothing we were sent.
            lastReplayId = response.getLatestReplayId();
        }
        if (response.getPendingNumRequested() == 0) {
            StreamObserver<FetchRequest> current = requests;
            if (current != null) {
                current.onNext(FetchRequest.newBuilder().setTopicName(topic).setNumRequested(settings.getBatchSize()).build());
            }
        }
    }

    private SalesforceEvent decode(ConsumerEvent consumerEvent) {
        var event = consumerEvent.getEvent();
        Schema schema = schemas.schemaById(event.getSchemaId());
        try {
            GenericRecord record = new GenericDatumReader<GenericRecord>(schema)
                    .read(null, DecoderFactory.get().binaryDecoder(event.getPayload().toByteArray(), null));
            return new SalesforceEvent(topic, event.getId(), consumerEvent.getReplayId(), event.getSchemaId(), record);
        } catch (IOException e) {
            throw new IllegalStateException("Could not decode " + topic + " event " + event.getId(), e);
        }
    }

    private void failed(int failedGeneration, Throwable error) {
        long delayMillis;
        synchronized (this) {
            if (stopped || failedGeneration != generation) return;
            generation++; // later callbacks from the failed stream are now stale
            requests = null;
            consecutiveFailures++;
            state = SubscriptionState.RECONNECTING;
            long initial = settings.getInitialBackoff().toMillis();
            long max = settings.getMaxBackoff().toMillis();
            int exponent = Math.min(consecutiveFailures - 1, 20);
            delayMillis = Math.min(max, initial * (1L << exponent));
        }
        Status status = error == null
                ? Status.UNAVAILABLE.withDescription("server closed the stream")
                : Status.fromThrowable(error);
        if (status.getCode() == Status.Code.UNAUTHENTICATED) {
            client.authenticator().invalidate();
        }
        if (lastReplayId != null && isBadReplayId(status)) {
            // The saved position is too old or not valid any more. Starting over may skip events, so say so loudly.
            log.warn("Salesforce rejected replay ID {} for {} ({}). Restarting from {}; events in between may be missed.",
                    hex(lastReplayId), topic, status.getDescription(), settings.getInitialReplay());
            lastReplayId = null;
        }
        log.warn("Subscription to {} dropped ({}); reconnecting in {} ms", topic, status, delayMillis, error);
        scheduler.schedule(this::connect, delayMillis, TimeUnit.MILLISECONDS);
    }

    private static boolean isBadReplayId(Status status) {
        String description = status.getDescription();
        return status.getCode() == Status.Code.INVALID_ARGUMENT
                && description != null
                && description.toLowerCase(Locale.ROOT).contains("replay");
    }

    private static String hex(ByteString replayId) {
        return replayId == null ? "none" : HexFormat.of().formatHex(replayId.toByteArray());
    }

    /** Callbacks for one stream. Stale streams (an older generation) are ignored. */
    private final class Responses implements StreamObserver<FetchResponse> {
        private final int streamGeneration;

        Responses(int streamGeneration) {
            this.streamGeneration = streamGeneration;
        }

        private boolean current() {
            return !stopped && streamGeneration == generation;
        }

        @Override
        public void onNext(FetchResponse response) {
            if (!current()) return;
            try {
                onResponse(response);
            } catch (RuntimeException e) {
                // Most likely a schema lookup failed. Drop the stream without advancing the replay ID,
                // so the event is delivered again after reconnecting.
                log.error("Could not process a batch from {}", topic, e);
                StreamObserver<FetchRequest> current = requests;
                if (current instanceof ClientCallStreamObserver<FetchRequest> call) {
                    call.cancel("Event processing failed", e);
                }
                failed(streamGeneration, e);
            }
        }

        @Override
        public void onError(Throwable t) {
            if (current()) failed(streamGeneration, t);
        }

        @Override
        public void onCompleted() {
            if (current()) failed(streamGeneration, null);
        }
    }
}
