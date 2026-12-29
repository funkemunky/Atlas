package cc.funkemunky.api.bungee;

import cc.funkemunky.api.bungee.objects.Version;
import cc.funkemunky.api.handlers.ForgeHandler;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class BungeeSecurityTest {
    private static final String SECRET = "test-shared-secret-value-0123456789";
    private static final String WRONG_SECRET = "wrong-shared-secret-value-9876543210";

    // Java serialization stream header (AC ED 00 05) + TC_STRING "pwn"
    private static final byte[] FAKE_SERIALIZED_OBJECT = new byte[]{
            (byte) 0xAC, (byte) 0xED, 0x00, 0x05,
            0x74, 0x00, 0x03, 'p', 'w', 'n'
    };

    @Test
    public void testSignAndVerifyRoundTripAllDomains() {
        byte[] payload = new byte[]{1, 2, 3, 4, 5};
        String[] domains = new String[]{
                BungeeProtocol.DOMAIN_ATLAS_OUT,
                BungeeProtocol.DOMAIN_ATLAS_IN,
                BungeeProtocol.DOMAIN_BUNGEE_FORWARD
        };

        for (String domain : domains) {
            byte[] envelope = BungeeProtocol.sign(SECRET, domain, payload);
            assertArrayEquals(payload, BungeeProtocol.verifyAndUnwrap(SECRET, domain, envelope));
        }
    }

    @Test
    public void testDomainSeparationAndTamperRejection() {
        byte[] payload = new byte[]{10, 20, 30, 40};
        byte[] envelope = BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_ATLAS_OUT, payload);

        // Cross-domain replay must fail
        assertNull(BungeeProtocol.verifyAndUnwrap(SECRET, BungeeProtocol.DOMAIN_ATLAS_IN, envelope));
        assertNull(BungeeProtocol.verifyAndUnwrap(SECRET, BungeeProtocol.DOMAIN_BUNGEE_FORWARD, envelope));

        // Wrong secret must fail
        assertNull(BungeeProtocol.verifyAndUnwrap(WRONG_SECRET, BungeeProtocol.DOMAIN_ATLAS_OUT, envelope));

        // Bit-flip in payload must fail
        byte[] tamperedPayload = envelope.clone();
        tamperedPayload[tamperedPayload.length - 1] ^= 0x01;
        assertNull(BungeeProtocol.verifyAndUnwrap(SECRET, BungeeProtocol.DOMAIN_ATLAS_OUT, tamperedPayload));

        // Bit-flip in MAC must fail
        byte[] tamperedMac = envelope.clone();
        tamperedMac[BungeeProtocol.MAGIC.length] ^= (byte) 0x80;
        assertNull(BungeeProtocol.verifyAndUnwrap(SECRET, BungeeProtocol.DOMAIN_ATLAS_OUT, tamperedMac));

        // Bit-flip in magic header must fail
        byte[] tamperedMagic = envelope.clone();
        tamperedMagic[0] ^= 0x01;
        assertNull(BungeeProtocol.verifyAndUnwrap(SECRET, BungeeProtocol.DOMAIN_ATLAS_OUT, tamperedMagic));
    }

    @Test
    public void testFailClosedOnEmptyOrNullSecret() {
        byte[] payload = new byte[]{1, 2, 3};
        byte[] envelope = BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_ATLAS_IN, payload);

        assertFalse(BungeeProtocol.isValidSecret(null));
        assertFalse(BungeeProtocol.isValidSecret(""));
        assertFalse(BungeeProtocol.isValidSecret("   \t\n  "));
        assertFalse(BungeeProtocol.isValidSecret("a"));
        assertFalse(BungeeProtocol.isValidSecret("123456789012345"));
        assertFalse(BungeeProtocol.isValidSecret("   short   "));

        assertNull(BungeeProtocol.verifyAndUnwrap(null, BungeeProtocol.DOMAIN_ATLAS_IN, envelope));
        assertNull(BungeeProtocol.verifyAndUnwrap("", BungeeProtocol.DOMAIN_ATLAS_IN, envelope));
        assertNull(BungeeProtocol.verifyAndUnwrap("   ", BungeeProtocol.DOMAIN_ATLAS_IN, envelope));
        assertNull(BungeeProtocol.verifyAndUnwrap("a", BungeeProtocol.DOMAIN_ATLAS_IN, envelope));
        assertNull(BungeeProtocol.verifyAndUnwrap("123456789012345", BungeeProtocol.DOMAIN_ATLAS_IN, envelope));
        assertNull(BungeeProtocol.verifyAndUnwrap("   short   ", BungeeProtocol.DOMAIN_ATLAS_IN, envelope));

        for (String badSecret : new String[]{"", "a", "123456789012345", "   short   "}) {
            try {
                BungeeProtocol.sign(badSecret, BungeeProtocol.DOMAIN_ATLAS_OUT, payload);
                fail("Expected IllegalArgumentException for invalid secret: " + badSecret);
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
    }

    @Test
    public void testMaxEnvelopeBytesMatchesBukkitLimit() {
        assertEquals(32766, BungeeProtocol.MAX_ENVELOPE_BYTES);
        byte[] maxPayload = new byte[BungeeProtocol.MAX_BODY_BYTES];
        byte[] signed = BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_ATLAS_OUT, maxPayload);
        assertEquals(BungeeProtocol.MAX_ENVELOPE_BYTES, signed.length);
        assertArrayEquals(maxPayload, BungeeProtocol.verifyAndUnwrap(SECRET, BungeeProtocol.DOMAIN_ATLAS_OUT, signed));

        byte[] oversizedPayload = new byte[BungeeProtocol.MAX_BODY_BYTES + 1];
        try {
            BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_ATLAS_OUT, oversizedPayload);
            fail("Expected IllegalArgumentException for oversized payload");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void testGenerateSecretIsNonEmptyAndUnique() {
        String s1 = BungeeProtocol.generateSecret();
        String s2 = BungeeProtocol.generateSecret();
        assertTrue(BungeeProtocol.isValidSecret(s1));
        assertTrue(BungeeProtocol.isValidSecret(s2));
        assertNotEquals(s1, s2);
        assertTrue(s1.length() >= 40);
    }

    @Test
    public void testTypedObjectCodecRoundTrip() throws IOException {
        UUID uuid = UUID.randomUUID();
        byte[] rawBytes = new byte[]{0, 1, 2, (byte) 0xFF};
        List<Object> nestedList = Arrays.<Object>asList("a", 42, null, uuid);
        Set<Object> nestedSet = new LinkedHashSet<>(Arrays.<Object>asList("x", "y", 7L));
        Map<Object, Object> nestedMap = new LinkedHashMap<>();
        nestedMap.put("k1", nestedList);
        nestedMap.put("k2", nestedSet);

        Object[] input = new Object[]{
                null,
                Boolean.TRUE,
                (byte) -5,
                (short) 1234,
                'Z',
                999999,
                1234567890123L,
                1.5f,
                2.75d,
                "hello-atlas-utf8-\u2603",
                uuid,
                rawBytes,
                nestedList,
                nestedSet,
                nestedMap
        };

        byte[] encoded = BungeeProtocol.encodeObjects(input);
        Object[] decoded = BungeeProtocol.decodeObjects(encoded);

        assertEquals(input.length, decoded.length);
        assertNull(decoded[0]);
        assertEquals(Boolean.TRUE, decoded[1]);
        assertEquals((byte) -5, decoded[2]);
        assertEquals((short) 1234, decoded[3]);
        assertEquals('Z', decoded[4]);
        assertEquals(999999, decoded[5]);
        assertEquals(1234567890123L, decoded[6]);
        assertEquals(1.5f, decoded[7]);
        assertEquals(2.75d, decoded[8]);
        assertEquals("hello-atlas-utf8-\u2603", decoded[9]);
        assertEquals(uuid, decoded[10]);
        assertArrayEquals(rawBytes, (byte[]) decoded[11]);
        assertEquals(nestedList, decoded[12]);
        assertEquals(nestedSet, decoded[13]);
        assertEquals(nestedMap, decoded[14]);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testUnsupportedObjectTypeRejectedOnEncode() throws IOException {
        BungeeProtocol.encodeObjects(new Object());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testExcessiveDepthRejectedOnEncode() throws IOException {
        Object current = "leaf";
        for (int i = 0; i < BungeeProtocol.MAX_DEPTH + 2; i++) {
            current = Collections.singletonList(current);
        }
        BungeeProtocol.encodeObjects(current);
    }

    @Test
    public void testMalformedAndDoSPayloadsRejectedOnDecode() throws IOException {
        // Negative count
        assertDecodeFails(intBytes(-1));
        // Huge count
        assertDecodeFails(intBytes(Integer.MAX_VALUE));
        // Exceeds MAX_OBJECTS
        assertDecodeFails(intBytes(BungeeProtocol.MAX_OBJECTS + 1));

        // Unknown tag
        ByteArrayOutputStream unknownTag = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(unknownTag);
        dos.writeInt(1);
        dos.writeByte(99);
        assertDecodeFails(unknownTag.toByteArray());

        // Trailing bytes
        byte[] valid = BungeeProtocol.encodeObjects("ok");
        byte[] withTrailing = Arrays.copyOf(valid, valid.length + 1);
        withTrailing[withTrailing.length - 1] = 0x42;
        assertDecodeFails(withTrailing);

        // Oversized string length claiming more bytes than available
        ByteArrayOutputStream hugeString = new ByteArrayOutputStream();
        dos = new DataOutputStream(hugeString);
        dos.writeInt(1);
        dos.writeByte(9); // TAG_STRING
        dos.writeInt(10000);
        dos.writeByte('a');
        assertDecodeFails(hugeString.toByteArray());

        // Excessive nesting depth crafted directly on wire
        ByteArrayOutputStream deepList = new ByteArrayOutputStream();
        dos = new DataOutputStream(deepList);
        dos.writeInt(1);
        for (int i = 0; i < BungeeProtocol.MAX_DEPTH + 2; i++) {
            dos.writeByte(12); // TAG_LIST
            dos.writeInt(1);
        }
        dos.writeByte(0); // TAG_NULL
        assertDecodeFails(deepList.toByteArray());

        // Excessive collection size
        ByteArrayOutputStream hugeList = new ByteArrayOutputStream();
        dos = new DataOutputStream(hugeList);
        dos.writeInt(1);
        dos.writeByte(12);
        dos.writeInt(BungeeProtocol.MAX_COLLECTION_SIZE + 1);
        assertDecodeFails(hugeList.toByteArray());
    }

    @Test
    public void testExploitPoCsRejectedByBungeeManager() throws IOException {
        AtomicInteger eventCount = new AtomicInteger();
        AtomicInteger modsCount = new AtomicInteger();
        BungeeManager manager = new BungeeManager(true, SECRET, new BungeeManager.IncomingActionHandler() {
            @Override
            public void onReceiveObjects(Object[] objects, String channel) {
                eventCount.incrementAndGet();
            }

            @Override
            public void onReceiveMods(UUID uuid, Map<String, String> mods) {
                modsCount.incrementAndGet();
            }
        });

        // 1. Legacy "Bungee" channel Forward with serialized bytes
        ByteArrayOutputStream bungeeForward = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(bungeeForward);
        dos.writeUTF("Forward");
        dos.writeShort(FAKE_SERIALIZED_OBJECT.length);
        dos.write(FAKE_SERIALIZED_OBJECT);
        assertFalse(manager.handleIncomingMessage("Bungee", bungeeForward.toByteArray()));

        // 2. "BungeeCord" channel Forward with raw unsigned serialized bytes
        assertFalse(manager.handleIncomingMessage("BungeeCord", bungeeForward.toByteArray()));

        // 3. "atlas:in" with raw serialized bytes (mods / sendObjects / version)
        assertFalse(manager.handleIncomingMessage("atlas:in", FAKE_SERIALIZED_OBJECT));

        // 4. Cross-domain replay: payload signed for atlas:out sent to atlas:in
        byte[] crossDomain = BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_ATLAS_OUT, BungeeProtocol.encodeHeartbeat(false));
        assertFalse(manager.handleIncomingMessage("atlas:in", crossDomain));

        // 5. Validly signed payload rejected when isBungee == false
        BungeeManager disabledManager = new BungeeManager(false, SECRET, new BungeeManager.IncomingActionHandler() {
            @Override
            public void onReceiveObjects(Object[] objects, String channel) {
                eventCount.incrementAndGet();
            }

            @Override
            public void onReceiveMods(UUID uuid, Map<String, String> mods) {
                modsCount.incrementAndGet();
            }
        });
        byte[] validHeartbeat = BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_ATLAS_IN, BungeeProtocol.encodeHeartbeat(false));
        assertFalse(disabledManager.handleIncomingMessage("atlas:in", validHeartbeat));
        assertFalse(disabledManager.isAtlasBungeeInstalled());

        // 6. Validly signed payload rejected when secret is empty (fail closed)
        BungeeManager noSecretManager = new BungeeManager(true, "", new BungeeManager.IncomingActionHandler() {
            @Override
            public void onReceiveObjects(Object[] objects, String channel) {
                eventCount.incrementAndGet();
            }

            @Override
            public void onReceiveMods(UUID uuid, Map<String, String> mods) {
                modsCount.incrementAndGet();
            }
        });
        assertFalse(noSecretManager.isAuthenticated());
        assertFalse(noSecretManager.handleIncomingMessage("atlas:in", validHeartbeat));

        assertEquals(0, eventCount.get());
        assertEquals(0, modsCount.get());
    }

    @Test
    public void testAuthenticatedEndToEndHandling() throws IOException {
        AtomicReference<Object[]> receivedObjects = new AtomicReference<>();
        AtomicReference<String> receivedChannel = new AtomicReference<>();
        AtomicReference<UUID> receivedModsUuid = new AtomicReference<>();
        AtomicReference<Map<String, String>> receivedMods = new AtomicReference<>();

        BungeeManager manager = new BungeeManager(true, SECRET, new BungeeManager.IncomingActionHandler() {
            @Override
            public void onReceiveObjects(Object[] objects, String channel) {
                receivedObjects.set(objects);
                receivedChannel.set(channel);
            }

            @Override
            public void onReceiveMods(UUID uuid, Map<String, String> mods) {
                receivedModsUuid.set(uuid);
                receivedMods.set(mods);
            }
        });

        // heartbeat (exact proxy wire format: UTF("heartbeat") with no trailing boolean)
        ByteArrayOutputStream hbRaw = new ByteArrayOutputStream();
        new DataOutputStream(hbRaw).writeUTF("heartbeat");
        byte[] hb = BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_ATLAS_IN, hbRaw.toByteArray());
        assertTrue(manager.handleIncomingMessage("atlas:in", hb));
        assertTrue(manager.isAtlasBungeeInstalled());

        // version
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream versionOut = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(versionOut);
        dos.writeUTF("version");
        dos.writeBoolean(true);
        dos.writeInt(760);
        dos.writeLong(uuid.getMostSignificantBits());
        dos.writeLong(uuid.getLeastSignificantBits());
        dos.writeUTF("vanilla");
        dos.writeBoolean(false);
        byte[] signedVersion = BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_ATLAS_IN, versionOut.toByteArray());
        assertTrue(manager.handleIncomingMessage("atlas:in", signedVersion));
        Version version = manager.getVersionsMap().get(uuid);
        assertNotNull(version);
        assertEquals(760, version.version);
        assertEquals("vanilla", version.brand);
        assertFalse(version.legacy);

        // mods
        ByteArrayOutputStream modsOut = new ByteArrayOutputStream();
        dos = new DataOutputStream(modsOut);
        dos.writeUTF("mods");
        dos.writeLong(uuid.getMostSignificantBits());
        dos.writeLong(uuid.getLeastSignificantBits());
        dos.writeBoolean(true);
        dos.writeInt(1);
        dos.writeUTF("forge");
        dos.writeUTF("14.23.5.2860");
        byte[] signedMods = BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_ATLAS_IN, modsOut.toByteArray());
        assertTrue(manager.handleIncomingMessage("atlas:in", signedMods));
        assertEquals(uuid, receivedModsUuid.get());
        assertEquals("14.23.5.2860", receivedMods.get().get("forge"));

        // atlas:in sendObjects
        byte[] encodedObjects = BungeeProtocol.encodeObjects("alert", 7);
        byte[] sendObjectsEnv = BungeeProtocol.encodeSendObjectsEnvelope("all_override", encodedObjects);
        byte[] signedSendObjects = BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_ATLAS_IN, sendObjectsEnv);
        assertTrue(manager.handleIncomingMessage("atlas:in", signedSendObjects));
        assertEquals("all_override", receivedChannel.get());
        assertArrayEquals(new Object[]{"alert", 7}, receivedObjects.get());

        // BungeeCord Forward
        receivedObjects.set(null);
        receivedChannel.set(null);
        byte[] forwardObjects = BungeeProtocol.encodeObjects("fwd-msg", 99L);
        byte[] signedForward = BungeeProtocol.sign(SECRET, BungeeProtocol.DOMAIN_BUNGEE_FORWARD, forwardObjects);
        ByteArrayOutputStream bungeeMsg = new ByteArrayOutputStream();
        dos = new DataOutputStream(bungeeMsg);
        dos.writeUTF("Forward");
        dos.writeShort(signedForward.length);
        dos.write(signedForward);
        assertTrue(manager.handleIncomingMessage("BungeeCord", bungeeMsg.toByteArray()));
        assertEquals("Forward", receivedChannel.get());
        assertArrayEquals(new Object[]{"fwd-msg", 99L}, receivedObjects.get());

        // BungeeCord GetServers rejected when unexpected
        ByteArrayOutputStream getServers = new ByteArrayOutputStream();
        dos = new DataOutputStream(getServers);
        dos.writeUTF("GetServers");
        dos.writeUTF("lobby, survival, minigames");
        assertFalse(manager.handleIncomingMessage("BungeeCord", getServers.toByteArray()));
        assertTrue(manager.getBungeeServers().isEmpty());

        // BungeeCord GetServers accepted once requested
        manager.markExpectingServersResponse();
        assertTrue(manager.handleIncomingMessage("bungeecord:main", getServers.toByteArray()));
        assertEquals(new ArrayList<>(Arrays.asList("lobby", "survival", "minigames")), manager.getBungeeServers());

        // bungeecord:main Forward
        receivedObjects.set(null);
        receivedChannel.set(null);
        assertTrue(manager.handleIncomingMessage("bungeecord:main", bungeeMsg.toByteArray()));
        assertEquals("Forward", receivedChannel.get());
        assertArrayEquals(new Object[]{"fwd-msg", 99L}, receivedObjects.get());
    }

    @Test
    public void testGoldenVectorCrossModuleParity() throws IOException {
        String secret = "golden-vector-secret-0123456789abcdef";
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        new DataOutputStream(payload).writeUTF("heartbeat");
        byte[] envelope = BungeeProtocol.sign(secret, BungeeProtocol.DOMAIN_ATLAS_IN, payload.toByteArray());
        String macHex = bytesToHex(Arrays.copyOfRange(envelope, BungeeProtocol.MAGIC.length, BungeeProtocol.HEADER_LENGTH));
        assertEquals("c771a9e88253de2d68cd842450f4773f11cb5e4111119fdc953532df4d0707da", macHex);
    }

    @Test
    public void testMaxTotalValuesRejectedOnDecode() throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        // 5 root lists * (1 list + 820 nulls) > 4096 total values
        dos.writeInt(5);
        for (int i = 0; i < 5; i++) {
            dos.writeByte(12); // TAG_LIST
            dos.writeInt(820);
            for (int j = 0; j < 820; j++) {
                dos.writeByte(0); // TAG_NULL
            }
        }
        assertDecodeFails(baos.toByteArray());
    }

    @Test
    public void testForgeVarIntModDataParsing() throws IOException {
        assertTrue(ForgeHandler.parseModData(null).getMods().isEmpty());
        assertTrue(ForgeHandler.parseModData(new byte[]{}).getMods().isEmpty());
        assertTrue(ForgeHandler.parseModData(new byte[]{2}).getMods().isEmpty());
        assertTrue(ForgeHandler.parseModData(new byte[]{2, 1, (byte) 0xFF}).getMods().isEmpty());
        assertTrue(ForgeHandler.parseModData(new byte[]{2, 1, 50, 'a'}).getMods().isEmpty());

        // Single mod
        byte[] single = new byte[]{2, 1, 3, 'f', 'o', 'o', 3, '1', '.', '0'};
        assertEquals("1.0", ForgeHandler.parseModData(single).getModsMap().get("foo"));

        // >= 128 mods (2-byte VarInt modCount) + >= 128-byte string (2-byte VarInt length)
        ByteArrayOutputStream many = new ByteArrayOutputStream();
        many.write(2);
        writeVarInt(many, 130);
        String longName = "m".repeat(140);
        for (int i = 0; i < 130; i++) {
            byte[] name = (i == 0 ? longName : "mod" + i).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] ver = "1.2.3".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            writeVarInt(many, name.length);
            many.write(name);
            writeVarInt(many, ver.length);
            many.write(ver);
        }
        Map<String, String> parsed = ForgeHandler.parseModData(many.toByteArray()).getModsMap();
        assertEquals(130, parsed.size());
        assertEquals("1.2.3", parsed.get(longName));
        assertEquals("1.2.3", parsed.get("mod129"));
    }

    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static byte[] intBytes(int v) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        new DataOutputStream(baos).writeInt(v);
        return baos.toByteArray();
    }

    private static void assertDecodeFails(byte[] data) {
        try {
            BungeeProtocol.decodeObjects(data);
            fail("Expected IOException for malformed payload");
        } catch (IOException expected) {
            // ok
        }
    }
}
