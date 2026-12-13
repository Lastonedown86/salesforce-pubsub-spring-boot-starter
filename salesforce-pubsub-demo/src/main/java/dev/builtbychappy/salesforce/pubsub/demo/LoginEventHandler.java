package dev.builtbychappy.salesforce.pubsub.demo;

import dev.builtbychappy.salesforce.pubsub.subscribe.SalesforceEvent;
import dev.builtbychappy.salesforce.pubsub.subscribe.SalesforceEventHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Logs every Salesforce login. LoginEventStream needs Event Monitoring (Real-Time Events) in the org. */
@Component
class LoginEventHandler implements SalesforceEventHandler {

    private static final Logger log = LoggerFactory.getLogger(LoginEventHandler.class);

    @Override
    public String topic() {
        return "/event/LoginEventStream";
    }

    @Override
    public void handle(SalesforceEvent event) {
        log.info("Login by {} from {} ({})", event.get("Username"), event.get("SourceIp"), event.get("Status"));
    }
}
