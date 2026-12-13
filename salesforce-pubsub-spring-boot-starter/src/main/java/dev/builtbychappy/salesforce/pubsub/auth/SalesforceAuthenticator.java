package dev.builtbychappy.salesforce.pubsub.auth;

import io.grpc.CallCredentials;

/**
 * Supplies credentials for Pub/Sub API calls. The starter provides {@link JwtBearerAuthenticator};
 * define your own bean of this type to log in another way.
 */
public interface SalesforceAuthenticator {

    /** Credentials for the next call, logging in only when there is no usable session. */
    CallCredentials credentials();

    /** Drops the cached session, for example after Salesforce rejected it. */
    void invalidate();

    /** Outcome of the most recent login, for health reporting. Never triggers a login. */
    AuthStatus status();
}
