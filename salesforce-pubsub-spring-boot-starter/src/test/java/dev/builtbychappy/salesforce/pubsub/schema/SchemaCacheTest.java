package dev.builtbychappy.salesforce.pubsub.schema;

import dev.builtbychappy.salesforce.pubsub.FakePubSub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaCacheTest {

    private final FakePubSub pubsub;
    private Instant now = Instant.parse("2026-12-13T12:00:00Z");
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    };

    SchemaCacheTest() throws Exception {
        pubsub = new FakePubSub();
    }

    @AfterEach
    void tearDown() throws Exception {
        pubsub.close();
    }

    @Test
    void cachesSchemasForeverAndTopicsForTheTtl() {
        SchemaCache cache = new SchemaCache(pubsub.client, Duration.ofMinutes(60), clock);

        assertThat(cache.schemaForTopic("/event/Test__e")).isEqualTo(FakePubSub.SCHEMA);
        cache.schemaForTopic("/event/Test__e");
        assertThat(pubsub.getTopicCalls).hasValue(1);
        assertThat(pubsub.getSchemaCalls).hasValue(1);

        now = now.plus(Duration.ofMinutes(61));
        cache.schemaForTopic("/event/Test__e");
        assertThat(pubsub.getTopicCalls).hasValue(2);
        assertThat(pubsub.getSchemaCalls).as("schema IDs never change meaning").hasValue(1);
    }

    @Test
    void evictingATopicLooksItUpAgain() {
        SchemaCache cache = new SchemaCache(pubsub.client, Duration.ofMinutes(60), clock);
        cache.schemaIdForTopic("/event/Test__e");

        cache.evictTopic("/event/Test__e");
        cache.schemaIdForTopic("/event/Test__e");

        assertThat(pubsub.getTopicCalls).hasValue(2);
    }
}
