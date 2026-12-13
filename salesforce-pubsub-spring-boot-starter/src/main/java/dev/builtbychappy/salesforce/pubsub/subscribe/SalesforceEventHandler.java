package dev.builtbychappy.salesforce.pubsub.subscribe;

/**
 * Receives events from one topic. Every bean of this type gets a subscription when the application
 * starts. Events on a topic are handled one at a time, in order.
 *
 * <pre>{@code
 * @Component
 * class LoginEvents implements SalesforceEventHandler {
 *     public String topic() { return "/event/LoginEventStream"; }
 *     public void handle(SalesforceEvent event) { log.info("Login by {}", event.get("Username")); }
 * }
 * }</pre>
 *
 * If {@link #handle} throws, the error is logged and the subscription moves on to the next event.
 */
public interface SalesforceEventHandler {

    /** Topic to subscribe to, for example /event/Order_Shipped__e or /data/AccountChangeEvent. */
    String topic();

    void handle(SalesforceEvent event) throws Exception;
}
