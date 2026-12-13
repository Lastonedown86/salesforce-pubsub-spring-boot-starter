package dev.builtbychappy.salesforce.pubsub.auth;

import dev.builtbychappy.salesforce.pubsub.TestKeys;
import dev.builtbychappy.salesforce.pubsub.autoconfigure.SalesforcePubSubProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class JwtBearerAuthenticatorTest {

    private static final String TOKEN_URL = "https://login.example.com/services/oauth2/token";
    private static final String TOKEN_BODY = """
            {"access_token":"00Dxx!token","instance_url":"https://acme.my.salesforce.com",
             "id":"https://login.example.com/id/00Dxx0000000001EAA/005xx000001X8Uz","token_type":"Bearer"}""";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-13T12:00:00Z"));
    private SalesforcePubSubProperties.Auth settings;
    private RestClient.Builder builder;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        settings = new SalesforcePubSubProperties.Auth();
        settings.setLoginUrl("https://login.example.com");
        settings.setClientId("connected-app-key");
        settings.setUsername("integration@example.com");
        settings.setPrivateKey(TestKeys.PEM_FILE.toString());
        builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
    }

    @Test
    void logsInOnceAndReusesTheSession() {
        server.expect(once(), requestTo(TOKEN_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(TOKEN_BODY, MediaType.APPLICATION_JSON));
        JwtBearerAuthenticator authenticator = new JwtBearerAuthenticator(settings, builder, clock);

        SalesforceSession first = (SalesforceSession) authenticator.credentials();
        SalesforceSession second = (SalesforceSession) authenticator.credentials();

        assertThat(second).isSameAs(first);
        assertThat(first.instanceUrl()).isEqualTo("https://acme.my.salesforce.com");
        assertThat(first.tenantId()).isEqualTo("00Dxx0000000001EAA");
        assertThat(first.toString()).doesNotContain("token");
        assertThat(authenticator.status().lastSuccess()).isEqualTo(clock.instant());
        server.verify();
    }

    @Test
    void sendsASignedJwtAssertion() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        server.expect(requestTo(TOKEN_URL))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(request -> body.set(request.getBody().toString()))
                .andRespond(withSuccess(TOKEN_BODY, MediaType.APPLICATION_JSON));
        JwtBearerAuthenticator authenticator = new JwtBearerAuthenticator(settings, builder, clock);

        authenticator.credentials();

        String form = URLDecoder.decode(body.get(), StandardCharsets.UTF_8);
        assertThat(form).contains("grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer");
        String assertion = form.substring(form.indexOf("assertion=") + "assertion=".length());
        Claims claims = Jwts.parser().verifyWith(TestKeys.KEY_PAIR.getPublic()).clock(() -> java.util.Date.from(clock.instant())).build()
                .parseSignedClaims(assertion).getPayload();
        assertThat(claims.getIssuer()).isEqualTo("connected-app-key");
        assertThat(claims.getSubject()).isEqualTo("integration@example.com");
        assertThat(claims.getAudience()).containsExactly("https://login.example.com");
        assertThat(claims.getExpiration().toInstant()).isEqualTo(clock.instant().plus(Duration.ofMinutes(3)));
    }

    @Test
    void logsInAgainAfterInvalidateOrWhenTheTokenIsOld() {
        server.expect(org.springframework.test.web.client.ExpectedCount.times(3), requestTo(TOKEN_URL))
                .andRespond(withSuccess(TOKEN_BODY, MediaType.APPLICATION_JSON));
        settings.setTokenMaxAge(Duration.ofMinutes(30));
        JwtBearerAuthenticator authenticator = new JwtBearerAuthenticator(settings, builder, clock);

        var first = authenticator.credentials();
        authenticator.invalidate();
        var second = authenticator.credentials();
        clock.advance(Duration.ofMinutes(31));
        var third = authenticator.credentials();

        assertThat(second).isNotSameAs(first);
        assertThat(third).isNotSameAs(second);
        server.verify();
    }

    @Test
    void reportsSalesforcesReasonWhenLoginFails() {
        server.expect(requestTo(TOKEN_URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"invalid_grant\",\"error_description\":\"user hasn't approved this consumer\"}"));
        JwtBearerAuthenticator authenticator = new JwtBearerAuthenticator(settings, builder, clock);

        assertThatThrownBy(authenticator::credentials)
                .isInstanceOf(SalesforceAuthException.class)
                .hasMessageContaining("400")
                .hasMessageContaining("user hasn't approved this consumer");
        assertThat(authenticator.status().failing()).isTrue();
        assertThat(authenticator.status().lastError()).contains("invalid_grant");
    }

    @Test
    void listsEveryMissingSetting() {
        SalesforcePubSubProperties.Auth empty = new SalesforcePubSubProperties.Auth();
        empty.setLoginUrl("");

        assertThatThrownBy(() -> new JwtBearerAuthenticator(empty, builder))
                .isInstanceOf(SalesforceAuthException.class)
                .hasMessageContaining("salesforce.pubsub.auth.login-url")
                .hasMessageContaining("salesforce.pubsub.auth.client-id")
                .hasMessageContaining("salesforce.pubsub.auth.username")
                .hasMessageContaining("salesforce.pubsub.auth.private-key");
    }

    @Test
    void explainsHowToConvertAPkcs1Key() {
        settings.setPrivateKey("-----BEGIN RSA PRIVATE KEY-----\nMIIE\n-----END RSA PRIVATE KEY-----");

        assertThatThrownBy(() -> new JwtBearerAuthenticator(settings, builder))
                .isInstanceOf(SalesforceAuthException.class)
                .hasMessageContaining("openssl pkcs8 -topk8");
    }

    @Test
    void acceptsTheKeyInlineAsPemText() {
        settings.setPrivateKey(TestKeys.PKCS8_PEM);

        assertThat(new JwtBearerAuthenticator(settings, builder)).isNotNull();
    }

    @Test
    void readsTheOrgIdFromTheIdentityUrl() {
        assertThat(JwtBearerAuthenticator.orgIdFromIdentityUrl("https://login.salesforce.com/id/00D5g000004ABCD/0055g00000XYZ"))
                .isEqualTo("00D5g000004ABCD");
        assertThatThrownBy(() -> JwtBearerAuthenticator.orgIdFromIdentityUrl("https://login.salesforce.com/other"))
                .isInstanceOf(SalesforceAuthException.class);
        assertThatThrownBy(() -> JwtBearerAuthenticator.orgIdFromIdentityUrl(null))
                .isInstanceOf(SalesforceAuthException.class);
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) { this.now = now; }

        void advance(Duration duration) { now = now.plus(duration); }

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
