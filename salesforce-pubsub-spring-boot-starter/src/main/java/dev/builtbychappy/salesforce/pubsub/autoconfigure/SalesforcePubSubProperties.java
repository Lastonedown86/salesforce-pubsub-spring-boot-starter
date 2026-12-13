package dev.builtbychappy.salesforce.pubsub.autoconfigure;

import com.salesforce.eventbus.protobuf.ReplayPreset;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Settings for the Salesforce Pub/Sub API starter, all under {@code salesforce.pubsub}.
 */
@ConfigurationProperties(prefix = "salesforce.pubsub")
public class SalesforcePubSubProperties {

    /** Turns the whole starter on or off. */
    private boolean enabled = true;

    private final Auth auth = new Auth();
    private final Grpc grpc = new Grpc();
    private final Subscribe subscribe = new Subscribe();
    private final Publish publish = new Publish();
    private final Schema schema = new Schema();

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Auth getAuth() { return auth; }
    public Grpc getGrpc() { return grpc; }
    public Subscribe getSubscribe() { return subscribe; }
    public Publish getPublish() { return publish; }
    public Schema getSchema() { return schema; }

    /** OAuth 2.0 JWT bearer flow settings for the connected app. */
    public static class Auth {
        /** Login URL, also used as the JWT audience. Use https://test.salesforce.com for sandboxes. */
        private String loginUrl = "https://login.salesforce.com";
        /** Connected app consumer key. */
        private String clientId;
        /** Salesforce username the integration runs as. */
        private String username;
        /**
         * PKCS#8 RSA private key matching the certificate on the connected app. Accepts a file path,
         * a {@code classpath:} or {@code file:} location, or the PEM text itself.
         */
        private String privateKey;
        /**
         * How long a session token is reused before a fresh login. Tokens are also renewed whenever
         * Salesforce rejects one, so this only needs to be shorter than the org's session timeout.
         */
        private Duration tokenMaxAge = Duration.ofMinutes(60);

        public String getLoginUrl() { return loginUrl; }
        public void setLoginUrl(String loginUrl) { this.loginUrl = loginUrl; }
        public String getClientId() { return clientId; }
        public void setClientId(String clientId) { this.clientId = clientId; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getPrivateKey() { return privateKey; }
        public void setPrivateKey(String privateKey) { this.privateKey = privateKey; }
        public Duration getTokenMaxAge() { return tokenMaxAge; }
        public void setTokenMaxAge(Duration tokenMaxAge) { this.tokenMaxAge = tokenMaxAge; }
    }

    /** gRPC channel settings. */
    public static class Grpc {
        /** Pub/Sub API host. */
        private String host = "api.pubsub.salesforce.com";
        /** Pub/Sub API port. */
        private int port = 7443;
        /** How long to wait for in-flight calls when the application shuts down. */
        private Duration shutdownTimeout = Duration.ofSeconds(30);
        /** Idle time after which the channel releases its connection. */
        private Duration idleTimeout = Duration.ofMinutes(30);

        public String getHost() { return host; }
        public void setHost(String host) { this.host = host; }
        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
        public Duration getShutdownTimeout() { return shutdownTimeout; }
        public void setShutdownTimeout(Duration shutdownTimeout) { this.shutdownTimeout = shutdownTimeout; }
        public Duration getIdleTimeout() { return idleTimeout; }
        public void setIdleTimeout(Duration idleTimeout) { this.idleTimeout = idleTimeout; }
    }

    /** Subscription settings. Subscriptions start for every SalesforceEventHandler bean. */
    public static class Subscribe {
        /** Starts subscriptions for handler beans. Set to false to only publish. */
        private boolean enabled = true;
        /** Events requested per fetch (Salesforce allows up to 100). */
        private int batchSize = 100;
        /** Where a subscription starts the first time. Reconnects always resume after the last event seen. */
        private ReplayPreset initialReplay = ReplayPreset.LATEST;
        /** First wait before reconnecting after a dropped stream. Doubles on each failure. */
        private Duration initialBackoff = Duration.ofSeconds(1);
        /** Longest wait between reconnect attempts. */
        private Duration maxBackoff = Duration.ofSeconds(60);

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public ReplayPreset getInitialReplay() { return initialReplay; }
        public void setInitialReplay(ReplayPreset initialReplay) { this.initialReplay = initialReplay; }
        public Duration getInitialBackoff() { return initialBackoff; }
        public void setInitialBackoff(Duration initialBackoff) { this.initialBackoff = initialBackoff; }
        public Duration getMaxBackoff() { return maxBackoff; }
        public void setMaxBackoff(Duration maxBackoff) { this.maxBackoff = maxBackoff; }
    }

    /** Publish settings. */
    public static class Publish {
        /** Attempts per publish when the API is unavailable (gRPC UNAVAILABLE). 1 turns retries off. */
        private int maxAttempts = 3;
        /** Wait between publish attempts. */
        private Duration backoff = Duration.ofSeconds(2);

        public int getMaxAttempts() { return maxAttempts; }
        public void setMaxAttempts(int maxAttempts) { this.maxAttempts = maxAttempts; }
        public Duration getBackoff() { return backoff; }
        public void setBackoff(Duration backoff) { this.backoff = backoff; }
    }

    /** Schema cache settings. */
    public static class Schema {
        /**
         * How long a topic's current schema ID is cached. Schemas themselves are immutable per ID and
         * stay cached; this only controls how soon a changed event definition is picked up for publishing.
         */
        private Duration topicCacheTtl = Duration.ofMinutes(60);

        public Duration getTopicCacheTtl() { return topicCacheTtl; }
        public void setTopicCacheTtl(Duration topicCacheTtl) { this.topicCacheTtl = topicCacheTtl; }
    }
}
