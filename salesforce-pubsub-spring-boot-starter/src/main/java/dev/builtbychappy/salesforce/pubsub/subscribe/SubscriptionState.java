package dev.builtbychappy.salesforce.pubsub.subscribe;

/** Where a topic subscription stands. */
public enum SubscriptionState {
    /** Opening the stream. */
    CONNECTING,
    /** Stream open and receiving. */
    CONNECTED,
    /** Stream dropped; waiting to reconnect. */
    RECONNECTING,
    /** Salesforce says this user can't subscribe to the topic; not retried. */
    NOT_SUBSCRIBABLE,
    /** Application shutting down. */
    STOPPED
}
