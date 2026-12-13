package dev.builtbychappy.salesforce.pubsub.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import dev.builtbychappy.salesforce.pubsub.autoconfigure.SalesforcePubSubProperties;
import io.grpc.CallCredentials;
import io.jsonwebtoken.Jwts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Logs in with the OAuth 2.0 JWT bearer flow and reuses the session until it is older than
 * {@code salesforce.pubsub.auth.token-max-age} or {@link #invalidate()} is called.
 */
public class JwtBearerAuthenticator implements SalesforceAuthenticator {

    private static final Logger log = LoggerFactory.getLogger(JwtBearerAuthenticator.class);
    private static final String TOKEN_PATH = "/services/oauth2/token";
    private static final String JWT_BEARER_GRANT = "urn:ietf:params:oauth:grant-type:jwt-bearer";
    private static final Duration JWT_LIFETIME = Duration.ofMinutes(3);

    private final SalesforcePubSubProperties.Auth settings;
    private final PrivateKey privateKey;
    private final RestClient restClient;
    private final Clock clock;

    private SalesforceSession session;
    private volatile AuthStatus status = AuthStatus.NONE;

    public JwtBearerAuthenticator(SalesforcePubSubProperties.Auth settings, RestClient.Builder restClientBuilder) {
        this(settings, restClientBuilder, Clock.systemUTC());
    }

    JwtBearerAuthenticator(SalesforcePubSubProperties.Auth settings, RestClient.Builder restClientBuilder, Clock clock) {
        requireSettings(settings);
        this.settings = settings;
        this.privateKey = PrivateKeyLoader.load(settings.getPrivateKey());
        this.restClient = restClientBuilder.build();
        this.clock = clock;
    }

    @Override
    public synchronized CallCredentials credentials() {
        Instant now = clock.instant();
        if (session == null || session.issuedAt().plus(settings.getTokenMaxAge()).isBefore(now)) {
            session = login(now);
        }
        return session;
    }

    @Override
    public synchronized void invalidate() {
        session = null;
    }

    @Override
    public AuthStatus status() {
        return status;
    }

    private SalesforceSession login(Instant now) {
        try {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", JWT_BEARER_GRANT);
            form.add("assertion", signedJwt(now));

            TokenResponse response = restClient.post()
                    .uri(settings.getLoginUrl() + TOKEN_PATH)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(TokenResponse.class);

            if (response == null || !StringUtils.hasText(response.accessToken())) {
                throw new SalesforceAuthException("Salesforce returned no access token");
            }
            SalesforceSession fresh = new SalesforceSession(
                    response.accessToken(), response.instanceUrl(), orgIdFromIdentityUrl(response.id()), now);
            status = new AuthStatus(now, status.lastFailure(), status.lastError());
            log.info("Logged in to Salesforce as {} ({})", settings.getUsername(), fresh.instanceUrl());
            return fresh;
        } catch (RestClientResponseException e) {
            // Salesforce explains JWT failures in the body, e.g. {"error":"invalid_grant","error_description":"user hasn't approved this consumer"}
            throw failed(now, "Salesforce login failed (" + e.getStatusCode().value() + "): " + e.getResponseBodyAsString(), e);
        } catch (SalesforceAuthException e) {
            throw failed(now, e.getMessage(), e);
        } catch (RuntimeException e) {
            throw failed(now, "Salesforce login failed: " + e.getMessage(), e);
        }
    }

    private SalesforceAuthException failed(Instant now, String message, Exception cause) {
        status = new AuthStatus(status.lastSuccess(), now, message);
        return cause instanceof SalesforceAuthException sae && sae.getMessage().equals(message)
                ? sae
                : new SalesforceAuthException(message, cause);
    }

    private String signedJwt(Instant now) {
        return Jwts.builder()
                .issuer(settings.getClientId())
                .subject(settings.getUsername())
                .audience().add(settings.getLoginUrl()).and()
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(JWT_LIFETIME)))
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact();
    }

    /** The identity URL ends in /id/{orgId}/{userId}. */
    static String orgIdFromIdentityUrl(String identityUrl) {
        if (!StringUtils.hasText(identityUrl)) {
            throw new SalesforceAuthException("Salesforce login response had no identity URL, so the org ID is unknown");
        }
        String[] segments = URI.create(identityUrl).getPath().split("/");
        for (int i = 0; i < segments.length - 1; i++) {
            if ("id".equals(segments[i])) {
                return segments[i + 1];
            }
        }
        throw new SalesforceAuthException("Could not read the org ID from identity URL " + identityUrl);
    }

    private static void requireSettings(SalesforcePubSubProperties.Auth settings) {
        List<String> missing = new ArrayList<>();
        if (!StringUtils.hasText(settings.getLoginUrl())) missing.add("salesforce.pubsub.auth.login-url");
        if (!StringUtils.hasText(settings.getClientId())) missing.add("salesforce.pubsub.auth.client-id");
        if (!StringUtils.hasText(settings.getUsername())) missing.add("salesforce.pubsub.auth.username");
        if (!StringUtils.hasText(settings.getPrivateKey())) missing.add("salesforce.pubsub.auth.private-key");
        if (!missing.isEmpty()) {
            throw new SalesforceAuthException("Missing Salesforce Pub/Sub settings: " + String.join(", ", missing)
                    + ". Set them, or set salesforce.pubsub.enabled=false.");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TokenResponse(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("instance_url") String instanceUrl,
            @JsonProperty("id") String id) {
    }
}
