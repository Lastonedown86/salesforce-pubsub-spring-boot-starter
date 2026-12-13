package dev.builtbychappy.salesforce.pubsub.auth;

import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/** Reads a PKCS#8 PEM RSA private key from PEM text, a file path, or a classpath:/file: location. */
final class PrivateKeyLoader {

    private static final String PKCS8_HEADER = "-----BEGIN PRIVATE KEY-----";
    private static final String PKCS1_HEADER = "-----BEGIN RSA PRIVATE KEY-----";

    private PrivateKeyLoader() {
    }

    static PrivateKey load(String keyOrLocation) {
        String pem = read(keyOrLocation);
        if (pem.contains(PKCS1_HEADER)) {
            throw new SalesforceAuthException("The private key is in PKCS#1 format (BEGIN RSA PRIVATE KEY). "
                    + "Convert it to PKCS#8 with: openssl pkcs8 -topk8 -nocrypt -in key.pem -out key-pkcs8.pem");
        }
        if (!pem.contains(PKCS8_HEADER)) {
            throw new SalesforceAuthException("The private key must be an unencrypted PKCS#8 PEM (BEGIN PRIVATE KEY).");
        }
        String base64 = pem.substring(pem.indexOf(PKCS8_HEADER) + PKCS8_HEADER.length())
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s+", "");
        try {
            byte[] der = Base64.getDecoder().decode(base64);
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new SalesforceAuthException("Could not parse the RSA private key", e);
        }
    }

    private static String read(String keyOrLocation) {
        if (keyOrLocation.contains("-----BEGIN")) {
            return keyOrLocation;
        }
        Resource resource = keyOrLocation.startsWith("classpath:") || keyOrLocation.startsWith("file:")
                ? new DefaultResourceLoader().getResource(keyOrLocation)
                : new FileSystemResource(keyOrLocation);
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new SalesforceAuthException("Could not read the private key from " + keyOrLocation, e);
        }
    }
}
