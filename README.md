# Salesforce Pub/Sub API Spring Boot Starter

[![CI](https://github.com/Lastonedown86/salesforce-pubsub-spring-boot-starter/actions/workflows/ci.yml/badge.svg?branch=master)](https://github.com/Lastonedown86/salesforce-pubsub-spring-boot-starter/actions/workflows/ci.yml)
[![CodeQL](https://github.com/Lastonedown86/salesforce-pubsub-spring-boot-starter/actions/workflows/codeql.yml/badge.svg?branch=master)](https://github.com/Lastonedown86/salesforce-pubsub-spring-boot-starter/actions/workflows/codeql.yml)

A Spring Boot starter for the [Salesforce Pub/Sub API](https://developer.salesforce.com/docs/platform/pub-sub-api/guide/intro.html).
Add the dependency, set four properties, and you can publish platform events and subscribe to them
without writing any gRPC, OAuth or Avro code.

- Logs in with the OAuth 2.0 JWT bearer flow and reuses the session until it expires or is rejected.
- Subscribes with flow control, hands each event to your handler as a decoded Avro record, and
  reconnects with backoff from the last replay ID it saw, so a dropped connection doesn't lose events.
  That position is kept in memory only; see [Limitations](#limitations) for what happens on restart.
- Publishes single events or batches, retries when the service is unavailable, and reports each
  event Salesforce rejects.
- Caches schemas, adds an Actuator health indicator, and lets you replace any bean with your own.

Requires Java 21 and Spring Boot 4.2 or later. Built and tested with Spring Boot 4.2.0.

## Modules

| Module | What it is |
| :--- | :--- |
| `salesforce-pubsub-spring-boot-starter` | The library you add to your app. |
| `salesforce-pubsub-demo` | A small app that uses the starter: subscribes to `LoginEventStream` and can publish one event at startup. |

## Add it to your project

The starter isn't on Maven Central yet. Until it is, install it locally:

```bash
./mvnw install -DskipTests
```

Then add:

```xml
<dependency>
    <groupId>dev.builtbychappy</groupId>
    <artifactId>salesforce-pubsub-spring-boot-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

## Set up Salesforce

1. Create a connected app with **Enable OAuth Settings** and **Use digital signatures** checked, and
   upload your certificate. Give it the `api`, `refresh_token` and `offline_access` scopes.
2. Set **Permitted Users** to *Admin approved users are pre-authorized* and add the integration
   user's profile or permission set.
3. Make sure that user can read (and, to publish, create) the events you use.

Make a key and certificate with OpenSSL. The starter needs the key as unencrypted PKCS#8
(`BEGIN PRIVATE KEY`):

```bash
openssl req -x509 -newkey rsa:2048 -nodes -days 365 \
  -keyout private-key.pem -out public-key.crt -subj "/CN=pubsub-client"
```

Upload `public-key.crt` to the connected app. Keep `private-key.pem` out of git. If you already have
a `BEGIN RSA PRIVATE KEY` file, convert it:
`openssl pkcs8 -topk8 -nocrypt -in key.pem -out private-key.pem`.

## Configure

```properties
salesforce.pubsub.auth.login-url=https://login.salesforce.com
salesforce.pubsub.auth.client-id=${SALESFORCE_CLIENT_ID}
salesforce.pubsub.auth.username=${SALESFORCE_USERNAME}
# A file path, a classpath: or file: location, or the PEM text itself.
salesforce.pubsub.auth.private-key=${SALESFORCE_PRIVATE_KEY}
```

If one of the four is missing, the app fails at startup and the error names the missing property.

| Property | Default | What it does |
| :--- | :--- | :--- |
| `salesforce.pubsub.enabled` | `true` | Set to `false` to turn the starter off. |
| `salesforce.pubsub.auth.login-url` | `https://login.salesforce.com` | Use `https://test.salesforce.com` for sandboxes, or your My Domain URL. |
| `salesforce.pubsub.auth.client-id` | | Connected app consumer key. |
| `salesforce.pubsub.auth.username` | | Integration user. |
| `salesforce.pubsub.auth.private-key` | | Key location or PEM text. |
| `salesforce.pubsub.auth.token-max-age` | `60m` | Log in again after this long, even if the session wasn't rejected. |
| `salesforce.pubsub.grpc.host` | `api.pubsub.salesforce.com` | Pub/Sub API host. |
| `salesforce.pubsub.grpc.port` | `7443` | Pub/Sub API port. |
| `salesforce.pubsub.grpc.idle-timeout` | `30m` | Close the connection after this long without calls. |
| `salesforce.pubsub.grpc.shutdown-timeout` | `30s` | How long to wait for calls to finish on shutdown. |
| `salesforce.pubsub.subscribe.enabled` | `true` | Set to `false` for a publish-only app. |
| `salesforce.pubsub.subscribe.batch-size` | `100` | Events requested at a time (the API allows up to 100). |
| `salesforce.pubsub.subscribe.initial-replay` | `LATEST` | `LATEST` or `EARLIEST`, used on first connect. |
| `salesforce.pubsub.subscribe.initial-backoff` | `1s` | First reconnect delay; doubles on each failure. |
| `salesforce.pubsub.subscribe.max-backoff` | `60s` | Longest reconnect delay. |
| `salesforce.pubsub.publish.max-attempts` | `3` | Attempts when the service is unavailable. |
| `salesforce.pubsub.publish.backoff` | `2s` | Wait between publish attempts. |
| `salesforce.pubsub.schema.topic-cache-ttl` | `60m` | How long to remember which schema a topic uses. |

## Subscribe

Declare a bean for each topic you want. The starter opens one subscription per topic when the app
starts and closes it on shutdown.

```java
@Component
class OrderShippedHandler implements SalesforceEventHandler {

    @Override
    public String topic() {
        return "/event/Order_Shipped__e";
    }

    @Override
    public void handle(SalesforceEvent event) {
        String orderId = String.valueOf(event.get("Order_Id__c"));
        // ...
    }
}
```

Events on a topic are handled one at a time, in order. If a handler throws, the error is logged with
the event ID and replay ID and the next event is handled, so a bad event doesn't stop the stream.
Handle your own retries or dead-lettering inside `handle` if you need them.

## Publish

```java
@Service
class Shipping {

    private final SalesforceEventPublisher publisher;

    Shipping(SalesforceEventPublisher publisher) {
        this.publisher = publisher;
    }

    void shipped(String orderId) {
        GenericRecord event = publisher.newRecord("/event/Order_Shipped__e")
                .set("CreatedDate", System.currentTimeMillis())
                .set("CreatedById", "005XXXXXXXXXXXXXXX")
                .set("Order_Id__c", orderId)
                .build();
        publisher.publish("/event/Order_Shipped__e", event);
    }
}
```

`newRecord` uses the topic's current schema. `publish` throws `PublishException` if the call fails or
Salesforce rejects an event; `eventErrors()` lists each rejected event with Salesforce's reason.

## Health

With Spring Boot Actuator on the classpath you get a `salesforcePubSub` health indicator. It never
logs in or calls Salesforce; it reports the connection state, the last login result and each
subscription's state. It is DOWN when the last login failed or a topic can't be subscribed to.
Turn it off with `management.health.salesforcePubSub.enabled=false`.

## Replace the defaults

Every bean is created only if you haven't defined your own: `SalesforceAuthenticator`,
`PubSubClient`, `SchemaCache`, `SalesforceEventPublisher` and `SubscriptionManager`. For example,
define your own `SalesforceAuthenticator` to log in another way.

## Limitations

- Replay positions are kept in memory. After a restart, subscriptions start from `initial-replay`
  (default `LATEST`), so events published while the app was down are not delivered. Storing replay
  IDs between restarts is planned; the design is in
  [ADR 0001](docs/adr/0001-durable-replay-ids.md).
- When a handler throws, the event is logged and skipped; it is not redelivered.
- The Pub/Sub API has no consumer groups. Every running instance of your app receives every event,
  so with several replicas each handler runs once per replica. Run one subscribing instance and set
  `salesforce.pubsub.subscribe.enabled=false` on the others.
- Only the JWT bearer flow is built in.
- Managed event subscriptions aren't supported yet.

## Run the demo

```bash
export SALESFORCE_CLIENT_ID=...
export SALESFORCE_USERNAME=...
export SALESFORCE_PRIVATE_KEY=/path/to/private-key.pem
./mvnw install -DskipTests
./mvnw -pl salesforce-pubsub-demo spring-boot:run
```

Set `demo.publish.topic` (and `demo.publish.created-by-id`) to publish one event at startup.

## Build

```bash
./mvnw verify
```

The tests run against an in-process fake of the Pub/Sub API, so they need no Salesforce org. The
Maven wrapper checks the SHA-256 of the Maven distribution it downloads.

## Contributing

Changes go to `master` through pull requests. CI (`./mvnw -B verify`) and CodeQL run on every pull
request and must pass before merging. Dependabot opens weekly pull requests for Maven dependencies
and GitHub Actions.

## Security

Please report vulnerabilities privately, not in a public issue. See [SECURITY.md](SECURITY.md).

## Release to Maven Central

The starter's pom has the metadata Maven Central requires, and a `release` profile that builds
sources and javadoc jars, signs them with GPG and uploads them through the Central Publisher Portal.
Uploads wait for a manual Publish click in the portal.

One-time setup:

1. Create an account at [central.sonatype.com](https://central.sonatype.com) and verify the
   `dev.builtbychappy` namespace with a DNS TXT record on `builtbychappy.dev`.
2. Create a GPG key and publish its public key to a key server.
3. Generate a portal user token and add it to `~/.m2/settings.xml` as server `central`.

Each release: set a version without `-SNAPSHOT`, then run

```bash
./mvnw -Prelease -pl salesforce-pubsub-spring-boot-starter deploy
```

## License

[MIT](LICENSE)
