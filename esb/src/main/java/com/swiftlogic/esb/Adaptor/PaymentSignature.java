package com.swiftlogic.esb.Adaptor;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks that a payment message comes from the gateway and wasn't changed. The header looks like
 * {@code t=1798800000,v1=<hex>}: the time in seconds, and the HMAC-SHA256 of "time.body" with a shared secret.
 */
@Component
public class PaymentSignature {

    private static final Pattern HEADER = Pattern.compile("t=(\\d{1,12}),v1=([0-9a-f]{64})");
    private static final Duration MAX_AGE = Duration.ofMinutes(5); // stops a recorded message from being sent again later

    private final SecretKeySpec key;
    private final Clock clock;

    @Autowired
    public PaymentSignature(@Value("${esb.payments.webhook-secret}") String secret) {
        this(secret, Clock.systemUTC());
    }

    public PaymentSignature(String secret, Clock clock) {
        Assert.hasText(secret, "esb.payments.webhook-secret is empty");
        this.key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        this.clock = clock;
    }

    public boolean isValid(String header, byte[] body) {
        Matcher parts = HEADER.matcher(header == null ? "" : header);
        if (!parts.matches()) {
            return false;
        }
        long seconds = Long.parseLong(parts.group(1));
        if (Math.abs(clock.instant().getEpochSecond() - seconds) > MAX_AGE.toSeconds()) {
            return false;
        }
        // Takes equally long wherever the two differ, so the time gives nothing away
        return MessageDigest.isEqual(hmac(seconds, body), HexFormat.of().parseHex(parts.group(2)));
    }

    private byte[] hmac(long seconds, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update((seconds + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e); // every Java has HmacSHA256
        }
    }
}
