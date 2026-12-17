package welsione.pi.sdk.util;

import java.security.SecureRandom;
import java.util.UUID;

/**
 * Identifiers used across the SDK.
 *
 * <p>Session entry ids are 8-char hex strings (pi's format); session ids are UUIDs.</p>
 */
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String HEX = "0123456789abcdef";

    private Ids() {
    }

    /** Random 8-char lowercase hex id, matching pi's session entry id format. */
    public static String entryId() {
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < 8; i++) {
            sb.append(HEX.charAt(RANDOM.nextInt(16)));
        }
        return sb.toString();
    }

    /** Random UUID string (session ids). */
    public static String uuid() {
        return UUID.randomUUID().toString();
    }

    /** Generate a time-ordered UUIDv7 string (48-bit timestamp + random bits). */
    public static String uuidv7() {
        long millis = System.currentTimeMillis();
        java.security.SecureRandom random = new java.security.SecureRandom();
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        bytes[0] = (byte) ((millis >> 40) & 0xff);
        bytes[1] = (byte) ((millis >> 32) & 0xff);
        bytes[2] = (byte) ((millis >> 24) & 0xff);
        bytes[3] = (byte) ((millis >> 16) & 0xff);
        bytes[4] = (byte) ((millis >> 8) & 0xff);
        bytes[5] = (byte) (millis & 0xff);
        bytes[6] = (byte) ((bytes[6] & 0x0f) | 0x70);
        bytes[8] = (byte) ((bytes[8] & 0x3f) | 0x80);
        long msb = 0;
        long lsb = 0;
        for (int i = 0; i < 8; i++) msb = (msb << 8) | (bytes[i] & 0xffL);
        for (int i = 8; i < 16; i++) lsb = (lsb << 8) | (bytes[i] & 0xffL);
        return new java.util.UUID(msb, lsb).toString();
    }
}