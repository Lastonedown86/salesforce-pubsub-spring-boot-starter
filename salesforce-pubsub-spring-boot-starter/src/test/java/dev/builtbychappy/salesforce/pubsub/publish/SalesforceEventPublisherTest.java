package dev.builtbychappy.salesforce.pubsub.publish;

import com.salesforce.eventbus.protobuf.PublishResponse;
import dev.builtbychappy.salesforce.pubsub.FakePubSub;
import dev.builtbychappy.salesforce.pubsub.schema.SchemaCache;
import io.grpc.Status;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.generic.GenericRecordBuilder;
import org.apache.avro.io.DecoderFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SalesforceEventPublisherTest {

    private static final String TOPIC = "/event/Test__e";

    private final FakePubSub pubsub;
    private final SalesforceEventPublisher publisher;

    SalesforceEventPublisherTest() throws Exception {
        pubsub = new FakePubSub();
        publisher = new SalesforceEventPublisher(pubsub.client, new SchemaCache(pubsub.client, Duration.ofMinutes(60)),
                3, Duration.ofMillis(1));
    }

    @AfterEach
    void tearDown() throws Exception {
        pubsub.close();
    }

    @Test
    void encodesTheEventWithTheTopicSchema() throws Exception {
        GenericRecord event = publisher.newRecord(TOPIC).set("CreatedDate", 42L).set("Name__c", "hello").build();

        var result = publisher.publish(TOPIC, event);

        assertThat(result.getReplayId().toStringUtf8()).isEqualTo("r0");
        var request = pubsub.publishRequests.get(0);
        assertThat(request.getTopicName()).isEqualTo(TOPIC);
        var sent = request.getEvents(0);
        assertThat(sent.getSchemaId()).isEqualTo(FakePubSub.SCHEMA_ID);
        assertThat(sent.getId()).isNotBlank();
        GenericRecord decoded = new GenericDatumReader<GenericRecord>(FakePubSub.SCHEMA)
                .read(null, DecoderFactory.get().binaryDecoder(sent.getPayload().toByteArray(), null));
        assertThat(decoded.get("Name__c").toString()).isEqualTo("hello");
        assertThat(decoded.get("CreatedDate")).isEqualTo(42L);
    }

    @Test
    void publishesABatchInOneCall() {
        GenericRecord one = publisher.newRecord(TOPIC).set("CreatedDate", 1L).build();
        GenericRecord two = publisher.newRecord(TOPIC).set("CreatedDate", 2L).build();

        assertThat(publisher.publish(TOPIC, List.of(one, two))).hasSize(2);
        assertThat(pubsub.publishRequests).hasSize(1);
        assertThat(pubsub.publishRequests.get(0).getEventsCount()).isEqualTo(2);
    }

    @Test
    void rejectedEventsRaiseAPublishExceptionWithEachError() {
        pubsub.publishBehaviour.add(request -> PublishResponse.newBuilder().setRpcId("rpc-9")
                .addResults(com.salesforce.eventbus.protobuf.PublishResult.newBuilder()
                        .setCorrelationKey(request.getEvents(0).getId())
                        .setError(com.salesforce.eventbus.protobuf.Error.newBuilder()
                                .setCode(com.salesforce.eventbus.protobuf.ErrorCode.PUBLISH)
                                .setMsg("Field Name__c is too long")))
                .build());
        GenericRecord event = publisher.newRecord(TOPIC).set("CreatedDate", 1L).build();

        assertThatThrownBy(() -> publisher.publish(TOPIC, event))
                .isInstanceOfSatisfying(PublishException.class, e ->
                        assertThat(e.eventErrors()).singleElement().asString().contains("Field Name__c is too long")
                                .contains(pubsub.publishRequests.get(0).getEvents(0).getId()));
        // The topic's schema is looked up again next time, in case the event definition changed.
        publisher.schemaFor(TOPIC);
        assertThat(pubsub.getTopicCalls).hasValue(2);
    }

    @Test
    void retriesWhenTheServiceIsUnavailable() {
        pubsub.publishBehaviour.add(request -> { throw Status.UNAVAILABLE.asRuntimeException(); });
        pubsub.publishBehaviour.add(request -> { throw Status.UNAVAILABLE.asRuntimeException(); });
        GenericRecord event = publisher.newRecord(TOPIC).set("CreatedDate", 1L).build();

        publisher.publish(TOPIC, event);

        assertThat(pubsub.publishRequests).hasSize(3);
    }

    @Test
    void givesUpAfterMaxAttempts() {
        for (int i = 0; i < 3; i++) {
            pubsub.publishBehaviour.add(request -> { throw Status.UNAVAILABLE.asRuntimeException(); });
        }
        GenericRecord event = publisher.newRecord(TOPIC).set("CreatedDate", 1L).build();

        assertThatThrownBy(() -> publisher.publish(TOPIC, event))
                .isInstanceOf(PublishException.class)
                .hasMessageContaining("3 attempt(s)");
    }

    @Test
    void doesNotRetryErrorsThatMayHaveBeenProcessed() {
        pubsub.publishBehaviour.add(request -> { throw Status.INTERNAL.asRuntimeException(); });
        GenericRecord event = publisher.newRecord(TOPIC).set("CreatedDate", 1L).build();

        assertThatThrownBy(() -> publisher.publish(TOPIC, event)).isInstanceOf(PublishException.class);
        assertThat(pubsub.publishRequests).hasSize(1);
    }

    @Test
    void logsInAgainOnceWhenTheTokenIsRejected() {
        pubsub.publishBehaviour.add(request -> { throw Status.UNAUTHENTICATED.asRuntimeException(); });
        GenericRecord event = publisher.newRecord(TOPIC).set("CreatedDate", 1L).build();

        publisher.publish(TOPIC, event);

        assertThat(pubsub.authenticator.invalidations).hasValue(1);
        assertThat(pubsub.accessTokensSeen).last().isEqualTo("token-2");
    }

    @Test
    void refusesARecordBuiltWithAnotherSchema() {
        Schema other = new Schema.Parser().parse(
                "{\"type\":\"record\",\"name\":\"Other__e\",\"fields\":[{\"name\":\"X\",\"type\":\"int\"}]}");
        GenericRecord event = new GenericRecordBuilder(other).set("X", 1).build();

        assertThatThrownBy(() -> publisher.publish(TOPIC, event)).isInstanceOf(IllegalArgumentException.class);
        assertThat(pubsub.publishRequests).isEmpty();
    }
}
