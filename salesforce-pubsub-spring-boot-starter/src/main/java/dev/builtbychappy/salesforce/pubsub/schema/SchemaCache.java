package dev.builtbychappy.salesforce.pubsub.schema;

import dev.builtbychappy.salesforce.pubsub.client.PubSubClient;
import org.apache.avro.Schema;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Caches Avro schemas by schema ID (an ID always names the same schema, so these never expire) and
 * each topic's current schema ID (which changes when the event definition changes, so it expires
 * after {@code salesforce.pubsub.schema.topic-cache-ttl}).
 */
public class SchemaCache {

    private final PubSubClient client;
    private final Duration topicTtl;
    private final Clock clock;
    private final Map<String, Schema> schemasById = new ConcurrentHashMap<>();
    private final Map<String, TopicEntry> topics = new ConcurrentHashMap<>();

    public SchemaCache(PubSubClient client, Duration topicTtl) {
        this(client, topicTtl, Clock.systemUTC());
    }

    SchemaCache(PubSubClient client, Duration topicTtl, Clock clock) {
        this.client = client;
        this.topicTtl = topicTtl;
        this.clock = clock;
    }

    /** The schema for an ID, fetched once. */
    public Schema schemaById(String schemaId) {
        return schemasById.computeIfAbsent(schemaId,
                id -> new Schema.Parser().parse(client.getSchema(id).getSchemaJson()));
    }

    /** The topic's current schema ID, refreshed after the TTL. */
    public String schemaIdForTopic(String topicName) {
        Instant now = clock.instant();
        TopicEntry entry = topics.compute(topicName, (name, existing) ->
                existing != null && existing.expiresAt().isAfter(now)
                        ? existing
                        : new TopicEntry(client.getTopic(name).getSchemaId(), now.plus(topicTtl)));
        return entry.schemaId();
    }

    /** The topic's current schema. Use it to build records for publishing. */
    public Schema schemaForTopic(String topicName) {
        return schemaById(schemaIdForTopic(topicName));
    }

    /** Forgets a topic's schema ID so the next publish looks it up again. */
    public void evictTopic(String topicName) {
        topics.remove(topicName);
    }

    private record TopicEntry(String schemaId, Instant expiresAt) {
    }
}
