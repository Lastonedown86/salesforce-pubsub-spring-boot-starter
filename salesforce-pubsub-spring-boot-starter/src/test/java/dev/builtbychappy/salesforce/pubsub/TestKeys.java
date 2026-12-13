package dev.builtbychappy.salesforce.pubsub;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** A throwaway RSA key made for the test run, so no key is kept in the repository. */
public final class TestKeys {

    public static final KeyPair KEY_PAIR = generate();
    public static final String PKCS8_PEM = "-----BEGIN PRIVATE KEY-----\n"
            + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(KEY_PAIR.getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----\n";
    public static final Path PEM_FILE = write();

    private TestKeys() {
    }

    private static KeyPair generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path write() {
        try {
            Path file = Files.createTempFile("test-private-key", ".pem");
            file.toFile().deleteOnExit();
            return Files.writeString(file, PKCS8_PEM);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
