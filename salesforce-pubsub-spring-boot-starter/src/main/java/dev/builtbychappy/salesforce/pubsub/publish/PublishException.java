package dev.builtbychappy.salesforce.pubsub.publish;

import java.util.List;

/** Publishing failed, either for the whole call or for some of the events in it. */
public class PublishException extends RuntimeException {

    private final List<String> eventErrors;

    public PublishException(String message, Throwable cause) {
        super(message, cause);
        this.eventErrors = List.of();
    }

    public PublishException(String message, List<String> eventErrors) {
        super(message + ": " + String.join("; ", eventErrors));
        this.eventErrors = List.copyOf(eventErrors);
    }

    /** Errors Salesforce reported for individual events, if any. */
    public List<String> eventErrors() {
        return eventErrors;
    }
}
