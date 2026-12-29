package cc.funkemunky.bungee.utils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UTFDataFormatException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

public final class AtlasBungeeProtocol {
    public static final byte[] MAGIC = new byte[]{'A', 'T', 'L', 0x01};
    public static final int MAC_LENGTH = 32;
    public static final int HEADER_LENGTH = MAGIC.length + MAC_LENGTH;
    public static final int MAX_ENVELOPE_BYTES = 32766;
    public static final int MAX_BODY_BYTES = MAX_ENVELOPE_BYTES - HEADER_LENGTH;
    public static final int MIN_SECRET_LENGTH = 16;
    public static final int MAX_MODS = 1024;

    public static final String DOMAIN_ATLAS_OUT = "atlas:out";
    public static final String DOMAIN_ATLAS_IN = "atlas:in";

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private AtlasBungeeProtocol() {
    }

    public static boolean isValidSecret(String secret) {
        return secret != null && secret.trim().length() >= MIN_SECRET_LENGTH;
    }

    public static String generateSecret() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static byte[] sign(String secret, String domain, byte[] payload) {
        if (!isValidSecret(secret)) {
            throw new IllegalArgumentException("Shared secret is not configured");
        }
        if (domain == null) {
            throw new IllegalArgumentException("Domain must not be null");
        }
        if (payload == null) {
            throw new IllegalArgumentException("Payload must not be null");
        }
        if (payload.length > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("Payload exceeds maximum length: " + payload.length);
        }

        byte[] mac = computeMac(secret.trim(), domain, payload);
        byte[] envelope = new byte[HEADER_LENGTH + payload.length];
        System.arraycopy(MAGIC, 0, envelope, 0, MAGIC.length);
        System.arraycopy(mac, 0, envelope, MAGIC.length, MAC_LENGTH);
        System.arraycopy(payload, 0, envelope, HEADER_LENGTH, payload.length);
        return envelope;
    }

    public static byte[] verifyAndUnwrap(String secret, String domain, byte[] envelope) {
        if (!isValidSecret(secret) || domain == null || envelope == null) {
            return null;
        }
        if (envelope.length < HEADER_LENGTH || envelope.length > MAX_ENVELOPE_BYTES) {
            return null;
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (envelope[i] != MAGIC[i]) {
                return null;
            }
        }

        byte[] providedMac = Arrays.copyOfRange(envelope, MAGIC.length, HEADER_LENGTH);
        byte[] payload = Arrays.copyOfRange(envelope, HEADER_LENGTH, envelope.length);
        byte[] expectedMac = computeMac(secret.trim(), domain, payload);
        if (!MessageDigest.isEqual(expectedMac, providedMac)) {
            return null;
        }
        return payload;
    }

    private static byte[] computeMac(String secret, String domain, byte[] payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            mac.update(domain.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0x00);
            mac.update(MAGIC);
            mac.update(payload);
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to compute HMAC-SHA256", e);
        }
    }

    public static byte[] encodeHeartbeatResponse() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeUTF("heartbeat");
        out.flush();
        return baos.toByteArray();
    }

    public static byte[] encodeVersionResponse(UUID uuid, int version, String brand, boolean legacy) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeUTF("version");
        out.writeBoolean(true);
        out.writeInt(version);
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
        out.writeUTF(brand != null ? brand : "");
        out.writeBoolean(legacy);
        out.flush();
        return baos.toByteArray();
    }

    public static byte[] encodeModsResponse(UUID uuid, Map<String, String> mods) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeUTF("mods");
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
        if (mods == null) {
            out.writeBoolean(false);
        } else {
            out.writeBoolean(true);
            int maxEntriesBytes = MAX_BODY_BYTES - baos.size() - 4;
            ByteArrayOutputStream entriesStream = new ByteArrayOutputStream();
            ByteArrayOutputStream entryStream = new ByteArrayOutputStream();
            int written = 0;
            for (Map.Entry<String, String> entry : mods.entrySet()) {
                if (written >= MAX_MODS) {
                    break;
                }
                String key = entry.getKey() != null ? entry.getKey() : "";
                String value = entry.getValue() != null ? entry.getValue() : "";
                entryStream.reset();
                try {
                    DataOutputStream entryOut = new DataOutputStream(entryStream);
                    entryOut.writeUTF(key);
                    entryOut.writeUTF(value);
                    entryOut.flush();
                } catch (UTFDataFormatException e) {
                    continue;
                }
                if (entriesStream.size() + entryStream.size() > maxEntriesBytes) {
                    break;
                }
                entryStream.writeTo(entriesStream);
                written++;
            }
            out.writeInt(written);
            out.write(entriesStream.toByteArray());
        }
        out.flush();
        return baos.toByteArray();
    }

    public static byte[] encodeSendObjectsForward(String serverField, byte[] objectPayload) throws IOException {
        if (serverField == null || objectPayload == null) {
            throw new IllegalArgumentException("serverField and objectPayload must not be null");
        }
        if (objectPayload.length > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("Object payload exceeds maximum length: " + objectPayload.length);
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeUTF("sendObjects");
        out.writeUTF(serverField);
        out.writeInt(objectPayload.length);
        out.write(objectPayload);
        out.flush();
        byte[] result = baos.toByteArray();
        if (result.length > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("sendObjects payload exceeds maximum length: " + result.length);
        }
        return result;
    }
}
