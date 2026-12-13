package dev.builtbychappy.salesforce.pubsub.auth;

import java.time.Instant;

/**
 * Result of the most recent login attempt.
 *
 * @param lastSuccess when a login last succeeded, or null
 * @param lastFailure when a login last failed, or null
 * @param lastError   message of the last failure, or null
 */
public record AuthStatus(Instant lastSuccess, Instant lastFailure, String lastError) {

    public static final AuthStatus NONE = new AuthStatus(null, null, null);

    /** True when the most recent attempt failed. */
    public boolean failing() {
        return lastFailure != null && (lastSuccess == null || lastFailure.isAfter(lastSuccess));
    }
}
