package dev.builtbychappy.salesforce.pubsub.subscribe;

import com.google.protobuf.ByteString;
import org.apache.avro.generic.GenericRecord;

/**
 * One event received from a subscription.
 *
 * @param topic    topic it arrived on, for example /event/LoginEventStream
 * @param eventId  the event's ID
 * @param replayId opaque replay ID; store it to resume from this point later
 * @param schemaId ID of the schema the payload was written with
 * @param payload  the decoded event fields
 */
public record SalesforceEvent(String topic, String eventId, ByteString replayId, String schemaId, GenericRecord payload) {

    /** A field from the payload, or null if the event has no such field. */
    public Object get(String field) {
        return payload.hasField(field) ? payload.get(field) : null;
    }
}
