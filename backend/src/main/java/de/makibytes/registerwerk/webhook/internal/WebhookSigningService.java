package de.makibytes.registerwerk.webhook.internal;

import org.springframework.stereotype.Component;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.MacService;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * HMAC-SHA256 request signing for outbound webhook deliveries (5D-09).
 *
 * <p>Scheme {@code v1}: {@code signature = hex(HMAC-SHA256(secret, timestamp + "." + deliveryId + "." + body))}
 * where {@code timestamp} is the unix-seconds value of {@code X-Registerwerk-Timestamp} and
 * {@code deliveryId} the value of {@code X-Registerwerk-Delivery}. Binding the timestamp and delivery id
 * lets receivers enforce a replay window and dedupe; the previous body-only signature is gone. During a
 * secret-rotation overlap the header carries one {@code v1=} value per valid secret.
 */
@Component
class WebhookSigningService {

    static final String SCHEME = "v1";
    private final SecureRandom random = new SecureRandom();
    private final MacService macs;

    WebhookSigningService(MacService macs) {
        this.macs = macs;
    }

    String generateSecret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Hex HMAC over {@code timestamp.deliveryId.body}. */
    String sign(long timestamp, UUID deliveryId, String body, String secret) {
        // The algorithm is part of the v1 wire scheme receivers verify, so it is named here, not taken from policy.
        return HexFormat.of().formatHex(macs.mac(CryptoPurpose.WEBHOOK_MAC, AlgorithmId.HMAC_SHA256,
                secret.getBytes(StandardCharsets.UTF_8),
                (timestamp + "." + deliveryId + "." + body).getBytes(StandardCharsets.UTF_8)));
    }

    /** The {@code X-Registerwerk-Signature} header value: {@code v1=<hex>[,v1=<hex>]}. */
    String signatureHeader(long timestamp, UUID deliveryId, String body, List<String> secrets) {
        return secrets.stream()
                .map(secret -> SCHEME + "=" + sign(timestamp, deliveryId, body, secret))
                .collect(Collectors.joining(","));
    }
}
