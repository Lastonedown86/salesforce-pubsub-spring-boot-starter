package dev.builtbychappy.salesforce.pubsub.publish;

import com.google.protobuf.ByteString;
import com.salesforce.eventbus.protobuf.ProducerEvent;
import com.salesforce.eventbus.protobuf.PublishRequest;
import com.salesforce.eventbus.protobuf.PublishResponse;
import com.salesforce.eventbus.protobuf.PublishResult;
import dev.builtbychappy.salesforce.pubsub.client.PubSubClient;
import dev.builtbychappy.salesforce.pubsub.schema.SchemaCache;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.generic.GenericRecordBuilder;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.EncoderFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Publishes platform events. Build records from {@link #newRecord(String)} so they match the topic's
 * current schema.
 *
 * <pre>{@code
 * GenericRecord order = publisher.newRecord("/event/Order_Shipped__e")
 *         .set("CreatedDate", System.currentTimeMillis())
 *         .set("CreatedById", userId)
 *         .set("Order_Number__c", "00012345")
 *         .build();
 * publisher.publish("/event/Order_Shipped__e", order);
 * }</pre>
 */
public class SalesforceEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(SalesforceEventPublisher.class);

    private final PubSubClient client;
    private final SchemaCache schemas;
    private final int maxAttempts;
    private final Duration backoff;

    public SalesforceEventPublisher(PubSubClient client, SchemaCache schemas, int maxAttempts, Duration backoff) {
        this.client = client;
        this.schemas = schemas;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.backoff = backoff;
    }

    /** A record builder for the topic's current schema. */
    public GenericRecordBuilder newRecord(String topicName) {
        return new GenericRecordBuilder(schemas.schemaForTopic(topicName));
    }

    /** The topic's current schema. */
    public Schema schemaFor(String topicName) {
        return schemas.schemaForTopic(topicName);
    }

    /** Publishes one event and returns its replay ID. */
    public PublishResult publish(String topicName, GenericRecord event) {
        return publish(topicName, List.of(event)).get(0);
    }

    /**
     * Publishes events in one call. Throws {@link PublishException} if the call fails or Salesforce
     * rejects any event; events it accepted are still published.
     */
    public List<PublishResult> publish(String topicName, List<GenericRecord> events) {
        String schemaId = schemas.schemaIdForTopic(topicName);
        Schema topicSchema = schemas.schemaById(schemaId);
        PublishRequest.Builder request = PublishRequest.newBuilder().setTopicName(topicName);
        for (GenericRecord event : events) {
            if (!topicSchema.equals(event.getSchema())) {
                // Encoding with one schema and labelling it with another would corrupt the event.
                throw new IllegalArgumentException("Event schema does not match the current schema of " + topicName
                        + ". Build events with newRecord(topic).");
            }
            request.addEvents(ProducerEvent.newBuilder()
                    .setId(UUID.randomUUID().toString()) // comes back as the result's correlation key
                    .setSchemaId(schemaId)
                    .setPayload(ByteString.copyFrom(encode(event))));
        }

        PublishResponse response = sendWithRetry(topicName, request.build());

        List<String> errors = new ArrayList<>();
        for (int i = 0; i < response.getResultsCount(); i++) {
            PublishResult result = response.getResults(i);
            if (result.hasError()) {
                errors.add("event " + i + " (" + result.getCorrelationKey() + "): "
                        + result.getError().getCode() + " " + result.getError().getMsg());
            }
        }
        if (!errors.isEmpty()) {
            // A changed event definition is a common cause; look the schema up again next time.
            schemas.evictTopic(topicName);
            throw new PublishException("Salesforce rejected events on " + topicName + " (rpc " + response.getRpcId() + ")", errors);
        }
        log.debug("Published {} event(s) to {} (rpc {})", events.size(), topicName, response.getRpcId());
        return response.getResultsList();
    }

    private PublishResponse sendWithRetry(String topicName, PublishRequest request) {
        for (int attempt = 1; ; attempt++) {
            try {
                return client.publish(request);
            } catch (StatusRuntimeException e) {
                // Only UNAVAILABLE is retried. It usually means the request never reached Salesforce;
                // other errors may mean some events were already published, and a retry would repeat them.
                boolean retryable = e.getStatus().getCode() == Status.Code.UNAVAILABLE;
                if (!retryable || attempt >= maxAttempts) {
                    throw new PublishException("Publish to " + topicName + " failed after " + attempt
                            + " attempt(s): " + e.getStatus(), e);
                }
                log.warn("Publish to {} failed ({}); retrying in {} (attempt {} of {})",
                        topicName, e.getStatus().getCode(), backoff, attempt + 1, maxAttempts);
                sleep(backoff);
            }
        }
    }

    private static byte[] encode(GenericRecord event) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            BinaryEncoder encoder = EncoderFactory.get().directBinaryEncoder(out, null);
            new GenericDatumWriter<GenericRecord>(event.getSchema()).write(event, encoder);
            encoder.flush();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not encode event as Avro", e);
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PublishException("Interrupted while waiting to retry a publish", e);
        }
    }
}
