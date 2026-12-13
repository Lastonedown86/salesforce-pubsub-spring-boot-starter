package dev.builtbychappy.salesforce.pubsub.client;

import com.salesforce.eventbus.protobuf.FetchRequest;
import com.salesforce.eventbus.protobuf.FetchResponse;
import com.salesforce.eventbus.protobuf.PubSubGrpc;
import com.salesforce.eventbus.protobuf.PublishRequest;
import com.salesforce.eventbus.protobuf.PublishResponse;
import com.salesforce.eventbus.protobuf.SchemaInfo;
import com.salesforce.eventbus.protobuf.SchemaRequest;
import com.salesforce.eventbus.protobuf.TopicInfo;
import com.salesforce.eventbus.protobuf.TopicRequest;
import dev.builtbychappy.salesforce.pubsub.auth.SalesforceAuthenticator;
import io.grpc.Channel;
import io.grpc.ClientInterceptors;
import io.grpc.ConnectivityState;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Thin wrapper over the generated Pub/Sub API stubs. Owns the gRPC channel, attaches credentials to
 * every call, and logs in again once when Salesforce rejects an expired session.
 */
public class PubSubClient implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(PubSubClient.class);
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(30);

    private final ManagedChannel managedChannel;
    private final Channel channel;
    private final SalesforceAuthenticator authenticator;
    private final Duration shutdownTimeout;

    public PubSubClient(ManagedChannel managedChannel, SalesforceAuthenticator authenticator, Duration shutdownTimeout) {
        this.managedChannel = managedChannel;
        this.channel = ClientInterceptors.intercept(managedChannel, new TraceIdInterceptor());
        this.authenticator = authenticator;
        this.shutdownTimeout = shutdownTimeout;
    }

    public TopicInfo getTopic(String topicName) {
        return withSession(stub -> stub.getTopic(TopicRequest.newBuilder().setTopicName(topicName).build()));
    }

    public SchemaInfo getSchema(String schemaId) {
        return withSession(stub -> stub.getSchema(SchemaRequest.newBuilder().setSchemaId(schemaId).build()));
    }

    public PublishResponse publish(PublishRequest request) {
        return withSession(stub -> stub.publish(request));
    }

    /**
     * Opens a Subscribe stream. Credentials are fetched now; a stream that fails with UNAUTHENTICATED
     * should call {@link SalesforceAuthenticator#invalidate()} before reconnecting.
     */
    public StreamObserver<FetchRequest> subscribe(StreamObserver<FetchResponse> responses) {
        return PubSubGrpc.newStub(channel)
                .withCallCredentials(authenticator.credentials())
                .subscribe(responses);
    }

    /** Current channel state, without trying to connect. */
    public ConnectivityState channelState() {
        return managedChannel.getState(false);
    }

    public SalesforceAuthenticator authenticator() {
        return authenticator;
    }

    private <T> T withSession(Function<PubSubGrpc.PubSubBlockingStub, T> call) {
        try {
            return call.apply(blockingStub());
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() != Status.Code.UNAUTHENTICATED) {
                throw e;
            }
            log.info("Salesforce rejected the session; logging in again");
            authenticator.invalidate();
            return call.apply(blockingStub());
        }
    }

    private PubSubGrpc.PubSubBlockingStub blockingStub() {
        // A deadline keeps a blackholed network from hanging startup or a publish forever.
        return PubSubGrpc.newBlockingStub(channel)
                .withCallCredentials(authenticator.credentials())
                .withDeadlineAfter(CALL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void destroy() throws InterruptedException {
        managedChannel.shutdown();
        if (!managedChannel.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
            log.warn("gRPC channel did not close within {}; forcing it closed", shutdownTimeout);
            managedChannel.shutdownNow();
        }
    }
}
