package dev.builtbychappy.salesforce.pubsub.subscribe;

import com.google.protobuf.ByteString;
import com.salesforce.eventbus.protobuf.FetchRequest;
import com.salesforce.eventbus.protobuf.FetchResponse;
import com.salesforce.eventbus.protobuf.ReplayPreset;
import dev.builtbychappy.salesforce.pubsub.FakePubSub;
import dev.builtbychappy.salesforce.pubsub.autoconfigure.SalesforcePubSubProperties;
import dev.builtbychappy.salesforce.pubsub.schema.SchemaCache;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class SubscriptionManagerTest {

    private static final String TOPIC = "/event/Test__e";

    private final FakePubSub pubsub;
    private final SalesforcePubSubProperties.Subscribe settings = new SalesforcePubSubProperties.Subscribe();
    private final BlockingQueue<SalesforceEvent> received = new LinkedBlockingQueue<>();
    private SubscriptionManager manager;

    SubscriptionManagerTest() throws Exception {
        pubsub = new FakePubSub();
        settings.setBatchSize(2);
        settings.setInitialBackoff(Duration.ofMillis(10));
        settings.setMaxBackoff(Duration.ofMillis(50));
    }

    @AfterEach
    void tearDown() throws Exception {
        if (manager != null) manager.stop();
        pubsub.close();
    }

    private void start(SalesforceEventHandler... handlers) {
        manager = new SubscriptionManager(List.of(handlers), pubsub.client,
                new SchemaCache(pubsub.client, Duration.ofMinutes(60)), settings);
        manager.start();
    }

    private SalesforceEventHandler handler(ThrowingConsumer body) {
        return new SalesforceEventHandler() {
            @Override public String topic() { return TOPIC; }
            @Override public void handle(SalesforceEvent event) throws Exception { body.accept(event); }
        };
    }

    private FetchRequest nextRequest() throws InterruptedException {
        FetchRequest request = pubsub.fetchRequests.poll(5, TimeUnit.SECONDS);
        assertThat(request).as("expected a FetchRequest").isNotNull();
        return request;
    }

    private StreamObserver<FetchResponse> nextStream() throws InterruptedException {
        StreamObserver<FetchResponse> stream = pubsub.streams.poll(5, TimeUnit.SECONDS);
        assertThat(stream).as("expected a subscribe stream").isNotNull();
        return stream;
    }

    @Test
    void deliversDecodedEventsAndAsksForMoreWhenTheBatchIsUsedUp() throws Exception {
        start(handler(received::add));
        StreamObserver<FetchResponse> stream = nextStream();
        FetchRequest first = nextRequest();
        assertThat(first.getTopicName()).isEqualTo(TOPIC);
        assertThat(first.getReplayPreset()).isEqualTo(ReplayPreset.LATEST);
        assertThat(first.getNumRequested()).isEqualTo(2);

        stream.onNext(FetchResponse.newBuilder()
                .addEvents(FakePubSub.event("e1", "replay-1", "first"))
                .addEvents(FakePubSub.event("e2", "replay-2", "second"))
                .setPendingNumRequested(0).build());

        SalesforceEvent one = received.poll(5, TimeUnit.SECONDS);
        SalesforceEvent two = received.poll(5, TimeUnit.SECONDS);
        assertThat(one.eventId()).isEqualTo("e1");
        assertThat(one.get("Name__c").toString()).isEqualTo("first");
        assertThat(two.replayId().toStringUtf8()).isEqualTo("replay-2");
        FetchRequest more = nextRequest();
        assertThat(more.getNumRequested()).isEqualTo(2);
        assertThat(manager.states()).containsEntry(TOPIC, SubscriptionState.CONNECTED);
    }

    @Test
    void doesNotAskForMoreWhileRequestsArePending() throws Exception {
        start(handler(received::add));
        StreamObserver<FetchResponse> stream = nextStream();
        nextRequest();

        stream.onNext(FetchResponse.newBuilder()
                .addEvents(FakePubSub.event("e1", "replay-1", "first"))
                .setPendingNumRequested(1).build());

        assertThat(received.poll(5, TimeUnit.SECONDS)).isNotNull();
        assertThat(pubsub.fetchRequests.poll(200, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void reconnectsFromTheLastReplayIdAfterTheStreamDrops() throws Exception {
        start(handler(received::add));
        StreamObserver<FetchResponse> stream = nextStream();
        nextRequest();
        stream.onNext(FetchResponse.newBuilder()
                .addEvents(FakePubSub.event("e1", "replay-1", "first"))
                .setPendingNumRequested(1).build());
        received.poll(5, TimeUnit.SECONDS);

        stream.onError(Status.UNAVAILABLE.withDescription("connection reset").asRuntimeException());

        nextStream();
        FetchRequest resume = nextRequest();
        assertThat(resume.getReplayPreset()).isEqualTo(ReplayPreset.CUSTOM);
        assertThat(resume.getReplayId()).isEqualTo(ByteString.copyFromUtf8("replay-1"));
    }

    @Test
    void keepalivesMoveTheResumePosition() throws Exception {
        start(handler(received::add));
        StreamObserver<FetchResponse> stream = nextStream();
        nextRequest();
        stream.onNext(FetchResponse.newBuilder()
                .setLatestReplayId(ByteString.copyFromUtf8("replay-77"))
                .setPendingNumRequested(2).build());

        stream.onCompleted();

        nextStream();
        assertThat(nextRequest().getReplayId()).isEqualTo(ByteString.copyFromUtf8("replay-77"));
    }

    @Test
    void startsOverWhenSalesforceRejectsTheReplayId() throws Exception {
        start(handler(received::add));
        StreamObserver<FetchResponse> stream = nextStream();
        nextRequest();
        stream.onNext(FetchResponse.newBuilder()
                .addEvents(FakePubSub.event("e1", "replay-1", "first"))
                .setPendingNumRequested(1).build());
        received.poll(5, TimeUnit.SECONDS);

        stream.onError(Status.INVALID_ARGUMENT.withDescription("The Replay ID validation failed").asRuntimeException());

        nextStream();
        assertThat(nextRequest().getReplayPreset()).isEqualTo(ReplayPreset.LATEST);
    }

    @Test
    void aFailingHandlerDoesNotStopTheOthersOrTheStream() throws Exception {
        start(handler(event -> { throw new IllegalStateException("boom"); }), handler(received::add));
        StreamObserver<FetchResponse> stream = nextStream();
        nextRequest();

        stream.onNext(FetchResponse.newBuilder()
                .addEvents(FakePubSub.event("e1", "replay-1", "first"))
                .addEvents(FakePubSub.event("e2", "replay-2", "second"))
                .setPendingNumRequested(0).build());

        assertThat(received.poll(5, TimeUnit.SECONDS).eventId()).isEqualTo("e1");
        assertThat(received.poll(5, TimeUnit.SECONDS).eventId()).isEqualTo("e2");
        nextRequest();
        assertThat(pubsub.streams).isEmpty();
    }

    @Test
    void logsInAgainWhenTheStreamIsRejectedForAuth() throws Exception {
        start(handler(received::add));
        StreamObserver<FetchResponse> stream = nextStream();
        nextRequest();

        stream.onError(Status.UNAUTHENTICATED.asRuntimeException());

        nextStream();
        nextRequest();
        assertThat(pubsub.authenticator.invalidations).hasValue(1);
        assertThat(pubsub.accessTokensSeen).last().isEqualTo("token-2");
    }

    @Test
    void reportsTopicsTheUserCannotSubscribeTo() {
        pubsub.canSubscribe = false;
        start(handler(received::add));

        await().atMost(Duration.ofSeconds(5))
                .until(() -> manager.states().get(TOPIC) == SubscriptionState.NOT_SUBSCRIBABLE);
        assertThat(pubsub.streams).isEmpty();
    }

    @Test
    void stopCancelsTheStreamAndDoesNotReconnect() throws Exception {
        start(handler(received::add));
        nextStream();
        nextRequest();

        manager.stop();

        assertThat(manager.isRunning()).isFalse();
        assertThat(pubsub.streams.poll(200, TimeUnit.MILLISECONDS)).isNull();
    }

    @FunctionalInterface
    interface ThrowingConsumer {
        void accept(SalesforceEvent event) throws Exception;
    }
}
