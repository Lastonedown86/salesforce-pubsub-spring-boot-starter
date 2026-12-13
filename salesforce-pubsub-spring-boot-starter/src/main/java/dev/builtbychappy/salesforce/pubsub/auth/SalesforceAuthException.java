package dev.builtbychappy.salesforce.pubsub.auth;

/** Login to Salesforce failed, or the auth settings are incomplete. */
public class SalesforceAuthException extends RuntimeException {

    public SalesforceAuthException(String message) {
        super(message);
    }

    public SalesforceAuthException(String message, Throwable cause) {
        super(message, cause);
    }
}
