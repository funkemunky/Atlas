package cc.funkemunky.api.bungee;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class BungeeProtocol {
    public static final byte[] MAGIC = new byte[]{'A', 'T', 'L', 0x01};
    public static final int MAC_LENGTH = 32;
    public static final int HEADER_LENGTH = MAGIC.length + MAC_LENGTH;
    public static final int MAX_ENVELOPE_BYTES = 32766;
    public static final int MAX_BODY_BYTES = MAX_ENVELOPE_BYTES - HEADER_LENGTH;
    public static final int MIN_SECRET_LENGTH = 16;

    public static final String DOMAIN_ATLAS_OUT = "atlas:out";
    public static final String DOMAIN_ATLAS_IN = "atlas:in";
    public static final String DOMAIN_BUNGEE_FORWARD = "bungee:forward";

    public static final int MAX_OBJECTS = 256;
    public static final int MAX_MODS = 1024;
    public static final int MAX_DEPTH = 8;
    public static final int MAX_COLLECTION_SIZE = 1024;
    public static final int MAX_TOTAL_VALUES = 4096;
    public static final int MAX_STRING_BYTES = MAX_BODY_BYTES;
    public static final int MAX_SERVERS = 1024;
    public static final int MAX_GET_SERVERS_LEN = 16384;

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private static final byte TAG_NULL = 0;
    private static final byte TAG_BOOLEAN = 1;
    private static final byte TAG_BYTE = 2;
    private static final byte TAG_SHORT = 3;
    private static final byte TAG_CHAR = 4;
    private static final byte TAG_INT = 5;
    private static final byte TAG_LONG = 6;
    private static final byte TAG_FLOAT = 7;
    private static final byte TAG_DOUBLE = 8;
    private static final byte TAG_STRING = 9;
    private static final byte TAG_UUID = 10;
    private static final byte TAG_BYTES = 11;
    private static final byte TAG_LIST = 12;
    private static final byte TAG_SET = 13;
    private static final byte TAG_MAP = 14;

    private BungeeProtocol() {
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
            throw new IllegalArgumentException("Bungee shared secret is not configured");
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

    public static byte[] encodeObjects(Object... objects) throws IOException {
        if (objects == null) {
            objects = new Object[0];
        }
        if (objects.length > MAX_OBJECTS) {
            throw new IllegalArgumentException("Object count exceeds maximum: " + objects.length);
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeInt(objects.length);
        int[] totalCount = new int[]{0};
        for (Object value : objects) {
            writeTypedValue(out, value, 0, totalCount);
        }
        out.flush();

        byte[] result = baos.toByteArray();
        if (result.length > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("Encoded object payload exceeds maximum length: " + result.length);
        }
        return result;
    }

    private static void writeTypedValue(DataOutputStream out, Object value, int depth, int[] totalCount) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("Object nesting depth exceeds maximum: " + MAX_DEPTH);
        }
        totalCount[0]++;
        if (totalCount[0] > MAX_TOTAL_VALUES) {
            throw new IllegalArgumentException("Total value count exceeds maximum: " + MAX_TOTAL_VALUES);
        }

        if (value == null) {
            out.writeByte(TAG_NULL);
        } else if (value instanceof Boolean) {
            out.writeByte(TAG_BOOLEAN);
            out.writeBoolean((Boolean) value);
        } else if (value instanceof Byte) {
            out.writeByte(TAG_BYTE);
            out.writeByte((Byte) value);
        } else if (value instanceof Short) {
            out.writeByte(TAG_SHORT);
            out.writeShort((Short) value);
        } else if (value instanceof Character) {
            out.writeByte(TAG_CHAR);
            out.writeChar((Character) value);
        } else if (value instanceof Integer) {
            out.writeByte(TAG_INT);
            out.writeInt((Integer) value);
        } else if (value instanceof Long) {
            out.writeByte(TAG_LONG);
            out.writeLong((Long) value);
        } else if (value instanceof Float) {
            out.writeByte(TAG_FLOAT);
            out.writeFloat((Float) value);
        } else if (value instanceof Double) {
            out.writeByte(TAG_DOUBLE);
            out.writeDouble((Double) value);
        } else if (value instanceof String) {
            byte[] utf8 = ((String) value).getBytes(StandardCharsets.UTF_8);
            if (utf8.length > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("String byte length exceeds maximum: " + utf8.length);
            }
            out.writeByte(TAG_STRING);
            out.writeInt(utf8.length);
            out.write(utf8);
        } else if (value instanceof UUID) {
            UUID uuid = (UUID) value;
            out.writeByte(TAG_UUID);
            out.writeLong(uuid.getMostSignificantBits());
            out.writeLong(uuid.getLeastSignificantBits());
        } else if (value instanceof byte[]) {
            byte[] bytes = (byte[]) value;
            if (bytes.length > MAX_BODY_BYTES) {
                throw new IllegalArgumentException("Byte array length exceeds maximum: " + bytes.length);
            }
            out.writeByte(TAG_BYTES);
            out.writeInt(bytes.length);
            out.write(bytes);
        } else if (value instanceof List<?>) {
            if (depth >= MAX_DEPTH) {
                throw new IllegalArgumentException("List nesting depth exceeds maximum: " + MAX_DEPTH);
            }
            List<?> list = (List<?>) value;
            if (list.size() > MAX_COLLECTION_SIZE) {
                throw new IllegalArgumentException("List size exceeds maximum: " + list.size());
            }
            out.writeByte(TAG_LIST);
            out.writeInt(list.size());
            for (Object item : list) {
                writeTypedValue(out, item, depth + 1, totalCount);
            }
        } else if (value instanceof Set<?>) {
            if (depth >= MAX_DEPTH) {
                throw new IllegalArgumentException("Set nesting depth exceeds maximum: " + MAX_DEPTH);
            }
            Set<?> set = (Set<?>) value;
            if (set.size() > MAX_COLLECTION_SIZE) {
                throw new IllegalArgumentException("Set size exceeds maximum: " + set.size());
            }
            out.writeByte(TAG_SET);
            out.writeInt(set.size());
            for (Object item : set) {
                writeTypedValue(out, item, depth + 1, totalCount);
            }
        } else if (value instanceof Map<?, ?>) {
            if (depth >= MAX_DEPTH) {
                throw new IllegalArgumentException("Map nesting depth exceeds maximum: " + MAX_DEPTH);
            }
            Map<?, ?> map = (Map<?, ?>) value;
            if (map.size() > MAX_COLLECTION_SIZE) {
                throw new IllegalArgumentException("Map size exceeds maximum: " + map.size());
            }
            out.writeByte(TAG_MAP);
            out.writeInt(map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                writeTypedValue(out, entry.getKey(), depth + 1, totalCount);
                writeTypedValue(out, entry.getValue(), depth + 1, totalCount);
            }
        } else {
            throw new IllegalArgumentException("Unsupported object type for Bungee transport: " + value.getClass().getName());
        }
    }

    public static Object[] decodeObjects(byte[] data) throws IOException {
        if (data == null || data.length > MAX_BODY_BYTES) {
            throw new IOException("Invalid object payload length");
        }

        ByteArrayInputStream bais = new ByteArrayInputStream(data);
        DataInputStream in = new DataInputStream(bais);
        int count = in.readInt();
        if (count < 0 || count > MAX_OBJECTS || count > bais.available()) {
            throw new IOException("Invalid object count: " + count);
        }

        Object[] objects = new Object[count];
        int[] totalCount = new int[]{0};
        for (int i = 0; i < count; i++) {
            objects[i] = readTypedValue(in, bais, 0, totalCount);
        }
        if (bais.available() != 0) {
            throw new IOException("Unexpected trailing bytes in object payload: " + bais.available());
        }
        return objects;
    }

    private static Object readTypedValue(DataInputStream in, ByteArrayInputStream bais, int depth, int[] totalCount) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("Object nesting depth exceeds maximum: " + MAX_DEPTH);
        }
        totalCount[0]++;
        if (totalCount[0] > MAX_TOTAL_VALUES) {
            throw new IOException("Total value count exceeds maximum: " + MAX_TOTAL_VALUES);
        }

        int tag = in.readUnsignedByte();
        switch (tag) {
            case TAG_NULL:
                return null;
            case TAG_BOOLEAN:
                return in.readBoolean();
            case TAG_BYTE:
                return in.readByte();
            case TAG_SHORT:
                return in.readShort();
            case TAG_CHAR:
                return in.readChar();
            case TAG_INT:
                return in.readInt();
            case TAG_LONG:
                return in.readLong();
            case TAG_FLOAT:
                return in.readFloat();
            case TAG_DOUBLE:
                return in.readDouble();
            case TAG_STRING: {
                int len = in.readInt();
                if (len < 0 || len > MAX_STRING_BYTES || len > bais.available()) {
                    throw new IOException("Invalid string byte length: " + len);
                }
                byte[] utf8 = new byte[len];
                in.readFully(utf8);
                return new String(utf8, StandardCharsets.UTF_8);
            }
            case TAG_UUID:
                return new UUID(in.readLong(), in.readLong());
            case TAG_BYTES: {
                int len = in.readInt();
                if (len < 0 || len > MAX_BODY_BYTES || len > bais.available()) {
                    throw new IOException("Invalid byte array length: " + len);
                }
                byte[] bytes = new byte[len];
                in.readFully(bytes);
                return bytes;
            }
            case TAG_LIST: {
                if (depth >= MAX_DEPTH) {
                    throw new IOException("List nesting depth exceeds maximum: " + MAX_DEPTH);
                }
                int size = in.readInt();
                if (size < 0 || size > MAX_COLLECTION_SIZE || size > bais.available()) {
                    throw new IOException("Invalid list size: " + size);
                }
                List<Object> list = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    list.add(readTypedValue(in, bais, depth + 1, totalCount));
                }
                return list;
            }
            case TAG_SET: {
                if (depth >= MAX_DEPTH) {
                    throw new IOException("Set nesting depth exceeds maximum: " + MAX_DEPTH);
                }
                int size = in.readInt();
                if (size < 0 || size > MAX_COLLECTION_SIZE || size > bais.available()) {
                    throw new IOException("Invalid set size: " + size);
                }
                Set<Object> set = new LinkedHashSet<>(size);
                for (int i = 0; i < size; i++) {
                    set.add(readTypedValue(in, bais, depth + 1, totalCount));
                }
                return set;
            }
            case TAG_MAP: {
                if (depth >= MAX_DEPTH) {
                    throw new IOException("Map nesting depth exceeds maximum: " + MAX_DEPTH);
                }
                int size = in.readInt();
                if (size < 0 || size > MAX_COLLECTION_SIZE || ((long) size * 2L) > bais.available()) {
                    throw new IOException("Invalid map size: " + size);
                }
                Map<Object, Object> map = new LinkedHashMap<>(size);
                for (int i = 0; i < size; i++) {
                    Object key = readTypedValue(in, bais, depth + 1, totalCount);
                    Object value = readTypedValue(in, bais, depth + 1, totalCount);
                    map.put(key, value);
                }
                return map;
            }
            default:
                throw new IOException("Unknown typed value tag: " + tag);
        }
    }

    public static byte[] encodeHeartbeat(boolean reloadChannels) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeUTF("heartbeat");
        out.writeBoolean(reloadChannels);
        out.flush();
        return baos.toByteArray();
    }

    public static byte[] encodeUuidRequest(String type, UUID uuid) throws IOException {
        if (type == null || uuid == null) {
            throw new IllegalArgumentException("type and uuid must not be null");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeUTF(type);
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
        out.flush();
        return baos.toByteArray();
    }

    public static byte[] encodeBroadcast(String message, String permission) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeUTF("broadcastMsg");
        out.writeUTF(message != null ? message : "");
        out.writeUTF(permission != null ? permission : "");
        out.flush();
        return baos.toByteArray();
    }

    public static byte[] encodeCommand(String command) throws IOException {
        if (command == null) {
            throw new IllegalArgumentException("command must not be null");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeUTF("commandBungee");
        out.writeUTF(command);
        out.flush();
        return baos.toByteArray();
    }

    public static byte[] encodeSendObjectsEnvelope(String serverField, byte[] encodedObjects) throws IOException {
        if (serverField == null || encodedObjects == null) {
            throw new IllegalArgumentException("serverField and encodedObjects must not be null");
        }
        if (encodedObjects.length > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("Encoded object payload exceeds maximum length: " + encodedObjects.length);
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeUTF("sendObjects");
        out.writeUTF(serverField);
        out.writeInt(encodedObjects.length);
        out.write(encodedObjects);
        out.flush();
        byte[] result = baos.toByteArray();
        if (result.length > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("sendObjects envelope exceeds maximum length: " + result.length);
        }
        return result;
    }
}
