package dev.builtbychappy.salesforce.pubsub;

import com.google.protobuf.ByteString;
import com.salesforce.eventbus.protobuf.ConsumerEvent;
import com.salesforce.eventbus.protobuf.FetchRequest;
import com.salesforce.eventbus.protobuf.FetchResponse;
import com.salesforce.eventbus.protobuf.ProducerEvent;
import com.salesforce.eventbus.protobuf.PubSubGrpc;
import com.salesforce.eventbus.protobuf.PublishRequest;
import com.salesforce.eventbus.protobuf.PublishResponse;
import com.salesforce.eventbus.protobuf.SchemaInfo;
import com.salesforce.eventbus.protobuf.SchemaRequest;
import com.salesforce.eventbus.protobuf.TopicInfo;
import com.salesforce.eventbus.protobuf.TopicRequest;
import dev.builtbychappy.salesforce.pubsub.auth.AuthStatus;
import dev.builtbychappy.salesforce.pubsub.auth.SalesforceAuthenticator;
import dev.builtbychappy.salesforce.pubsub.auth.SalesforceSession;
import dev.builtbychappy.salesforce.pubsub.client.PubSubClient;
import io.grpc.CallCredentials;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.EncoderFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** In-process stand-in for the Salesforce Pub/Sub API, plus a fake authenticator. */
public class FakePubSub extends PubSubGrpc.PubSubImplBase implements AutoCloseable {

    public static final String SCHEMA_ID = "schema-1";
    public static final Schema SCHEMA = new Schema.Parser().parse("""
            {"type":"record","name":"Test__e","namespace":"com.sforce.eventbus","fields":[
              {"name":"CreatedDate","type":"long"},
              {"name":"Name__c","type":["null","string"],"default":null}]}""");

    public final List<String> accessTokensSeen = new CopyOnWriteArrayList<>();
    public final AtomicInteger getTopicCalls = new AtomicInteger();
    public final AtomicInteger getSchemaCalls = new AtomicInteger();
    public final List<PublishRequest> publishRequests = new CopyOnWriteArrayList<>();
    public final Deque<Function<PublishRequest, PublishResponse>> publishBehaviour = new ArrayDeque<>();
    public final BlockingQueue<FetchRequest> fetchRequests = new LinkedBlockingQueue<>();
    public final BlockingQueue<StreamObserver<FetchResponse>> streams = new LinkedBlockingQueue<>();
    public volatile boolean canSubscribe = true;

    private final Server server;
    private final String name = "fake-pubsub-" + System.nanoTime();
    public final FakeAuthenticator authenticator = new FakeAuthenticator();
    public final PubSubClient client;

    public FakePubSub() throws IOException {
        ServerInterceptor captureToken = new ServerInterceptor() {
            @Override
            public <ReqT, RespT> io.grpc.ServerCall.Listener<ReqT> interceptCall(io.grpc.ServerCall<ReqT, RespT> call,
                    Metadata headers, io.grpc.ServerCallHandler<ReqT, RespT> next) {
                accessTokensSeen.add(headers.get(Metadata.Key.of("accesstoken", Metadata.ASCII_STRING_MARSHALLER)));
                return next.startCall(call, headers);
            }
        };
        server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(ServerInterceptors.intercept(this, captureToken)).build().start();
        client = new PubSubClient(InProcessChannelBuilder.forName(name).directExecutor().build(),
                authenticator, Duration.ofSeconds(1));
    }

    @Override
    public void getTopic(TopicRequest request, StreamObserver<TopicInfo> responses) {
        getTopicCalls.incrementAndGet();
        responses.onNext(TopicInfo.newBuilder().setTopicName(request.getTopicName())
                .setSchemaId(SCHEMA_ID).setCanSubscribe(canSubscribe).setCanPublish(true).build());
        responses.onCompleted();
    }

    @Override
    public void getSchema(SchemaRequest request, StreamObserver<SchemaInfo> responses) {
        getSchemaCalls.incrementAndGet();
        responses.onNext(SchemaInfo.newBuilder().setSchemaId(request.getSchemaId()).setSchemaJson(SCHEMA.toString()).build());
        responses.onCompleted();
    }

    @Override
    public void publish(PublishRequest request, StreamObserver<PublishResponse> responses) {
        publishRequests.add(request);
        Function<PublishRequest, PublishResponse> behaviour = publishBehaviour.poll();
        try {
            responses.onNext(behaviour != null ? behaviour.apply(request) : accepted(request));
            responses.onCompleted();
        } catch (RuntimeException e) {
            responses.onError(e);
        }
    }

    @Override
    public StreamObserver<FetchRequest> subscribe(StreamObserver<FetchResponse> responses) {
        streams.add(responses);
        return new StreamObserver<>() {
            public void onNext(FetchRequest request) { fetchRequests.add(request); }
            public void onError(Throwable t) { }
            public void onCompleted() { }
        };
    }

    public static PublishResponse accepted(PublishRequest request) {
        PublishResponse.Builder response = PublishResponse.newBuilder().setRpcId("rpc-1").setSchemaId(SCHEMA_ID);
        for (int i = 0; i < request.getEventsCount(); i++) {
            response.addResultsBuilder().setReplayId(ByteString.copyFromUtf8("r" + i));
        }
        return response.build();
    }

    public static ConsumerEvent event(String id, String replayId, String name) {
        GenericRecord record = new org.apache.avro.generic.GenericRecordBuilder(SCHEMA)
                .set("CreatedDate", 1L).set("Name__c", name).build();
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
            new GenericDatumWriter<GenericRecord>(SCHEMA).write(record, encoder);
            encoder.flush();
            return ConsumerEvent.newBuilder()
                    .setReplayId(ByteString.copyFromUtf8(replayId))
                    .setEvent(ProducerEvent.newBuilder().setId(id).setSchemaId(SCHEMA_ID)
                            .setPayload(ByteString.copyFrom(out.toByteArray())))
                    .build();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() throws Exception {
        client.destroy();
        server.shutdownNow();
    }

    /** Hands out numbered tokens so tests can see when a fresh login happened. */
    public static class FakeAuthenticator implements SalesforceAuthenticator {
        public final AtomicInteger logins = new AtomicInteger();
        public final AtomicInteger invalidations = new AtomicInteger();
        private SalesforceSession session;

        @Override
        public synchronized CallCredentials credentials() {
            if (session == null) {
                session = new SalesforceSession("token-" + logins.incrementAndGet(), "https://example.my.salesforce.com",
                        "00Dxx0000000001", Instant.now());
            }
            return session;
        }

        @Override
        public synchronized void invalidate() {
            invalidations.incrementAndGet();
            session = null;
        }

        @Override
        public AuthStatus status() {
            return AuthStatus.NONE;
        }
    }

}
