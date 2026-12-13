package dev.builtbychappy.salesforce.pubsub.auth;

import io.grpc.CallCredentials;
import io.grpc.Metadata;

import java.time.Instant;
import java.util.concurrent.Executor;

/**
 * A logged-in session. Also the gRPC credentials the Pub/Sub API expects: access token, instance URL
 * and org ID (tenant) sent as call metadata.
 */
public final class SalesforceSession extends CallCredentials {

    private static final Metadata.Key<String> ACCESS_TOKEN = key("accesstoken");
    private static final Metadata.Key<String> INSTANCE_URL = key("instanceurl");
    private static final Metadata.Key<String> TENANT_ID = key("tenantid");

    private final String accessToken;
    private final String instanceUrl;
    private final String tenantId;
    private final Instant issuedAt;

    public SalesforceSession(String accessToken, String instanceUrl, String tenantId, Instant issuedAt) {
        this.accessToken = accessToken;
        this.instanceUrl = instanceUrl;
        this.tenantId = tenantId;
        this.issuedAt = issuedAt;
    }

    public String instanceUrl() { return instanceUrl; }
    public String tenantId() { return tenantId; }
    public Instant issuedAt() { return issuedAt; }

    @Override
    public void applyRequestMetadata(RequestInfo requestInfo, Executor executor, MetadataApplier applier) {
        Metadata headers = new Metadata();
        headers.put(ACCESS_TOKEN, accessToken);
        headers.put(INSTANCE_URL, instanceUrl);
        headers.put(TENANT_ID, tenantId);
        applier.apply(headers);
    }

    @Override
    public String toString() {
        // Never print the token.
        return "SalesforceSession[instanceUrl=" + instanceUrl + ", tenantId=" + tenantId + ", issuedAt=" + issuedAt + "]";
    }

    private static Metadata.Key<String> key(String name) {
        return Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER);
    }
}
