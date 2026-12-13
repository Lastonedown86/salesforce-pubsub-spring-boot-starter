package dev.builtbychappy.salesforce.pubsub.demo;

import com.salesforce.eventbus.protobuf.PublishResult;
import dev.builtbychappy.salesforce.pubsub.publish.SalesforceEventPublisher;
import org.apache.avro.generic.GenericRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.HexFormat;

/**
 * Publishes one event when demo.publish.topic is set. The event needs CreatedDate and CreatedById;
 * add any custom fields your event defines.
 */
@Component
@ConditionalOnProperty("demo.publish.topic")
class PublishOnStartup implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PublishOnStartup.class);

    private final SalesforceEventPublisher publisher;
    private final String topic;
    private final String createdById;

    PublishOnStartup(SalesforceEventPublisher publisher,
                     @Value("${demo.publish.topic}") String topic,
                     @Value("${demo.publish.created-by-id}") String createdById) {
        this.publisher = publisher;
        this.topic = topic;
        this.createdById = createdById;
    }

    @Override
    public void run(ApplicationArguments args) {
        GenericRecord event = publisher.newRecord(topic)
                .set("CreatedDate", System.currentTimeMillis())
                .set("CreatedById", createdById)
                .build();
        PublishResult result = publisher.publish(topic, event);
        log.info("Published to {} with replay ID {}", topic, HexFormat.of().formatHex(result.getReplayId().toByteArray()));
    }
}
