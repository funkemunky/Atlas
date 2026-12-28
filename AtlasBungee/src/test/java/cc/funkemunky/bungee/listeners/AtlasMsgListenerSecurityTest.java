package cc.funkemunky.bungee.listeners;

import cc.funkemunky.bungee.data.ModData;
import cc.funkemunky.bungee.data.user.User;
import cc.funkemunky.bungee.utils.AtlasBungeeProtocol;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.PluginMessageEvent;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class AtlasMsgListenerSecurityTest {
    private static final String SECRET = "test-shared-secret-value-0123456789";
    private static final String WRONG_SECRET = "wrong-shared-secret-value-9876543210";

    // Java serialization stream header (AC ED 00 05) + TC_STRING "pwn"
    private static final byte[] FAKE_SERIALIZED_OBJECT = new byte[]{
            (byte) 0xAC, (byte) 0xED, 0x00, 0x05,
            0x74, 0x00, 0x03, 'p', 'w', 'n'
    };

    private static final class RecordingActions implements AtlasMsgListener.ProxyActions {
        final AtomicInteger reloadCount = new AtomicInteger();
        final List<String> commands = new ArrayList<>();
        final List<String> broadcasts = new ArrayList<>();
        final List<String> permBroadcasts = new ArrayList<>();
        final AtomicReference<String> lastChannel = new AtomicReference<>();
        final AtomicReference<byte[]> lastData = new AtomicReference<>();
        final AtomicReference<String> lastServerTarget = new AtomicReference<>();
        final AtomicInteger allServerSends = new AtomicInteger();
        final Map<UUID, User> users = new ConcurrentHashMap<>();

        int totalSideEffects() {
            return reloadCount.get() + commands.size() + broadcasts.size()
                    + permBroadcasts.size() + allServerSends.get()
                    + (lastData.get() != null ? 1 : 0);
        }

        @Override
        public void reloadChannels() {
            reloadCount.incrementAndGet();
        }

        @Override
        public void sendToServer(Server server, String channel, byte[] data) {
            lastChannel.set(channel);
            lastData.set(data);
        }

        @Override
        public void sendToAllServers(String channel, byte[] data) {
            allServerSends.incrementAndGet();
            lastChannel.set(channel);
            lastData.set(data);
        }

        @Override
        public void sendToNamedServer(String serverName, String channel, byte[] data) {
            lastServerTarget.set(serverName);
            lastChannel.set(channel);
            lastData.set(data);
        }

        @Override
        public void broadcast(String message) {
            broadcasts.add(message);
        }

        @Override
        public void broadcastWithPermission(String message, String permission) {
            permBroadcasts.add(permission + ":" + message);
        }

        @Override
        public User getUser(UUID uuid) {
            return users.computeIfAbsent(uuid, User::new);
        }

        @Override
        public void dispatchConsoleCommand(String command) {
            commands.add(command);
        }
    }

    private static ProxiedPlayer mockPlayer() {
        return (ProxiedPlayer) Proxy.newProxyInstance(
                ProxiedPlayer.class.getClassLoader(),
                new Class<?>[]{ProxiedPlayer.class},
                (proxy, method, args) -> null
        );
    }

    private static Server mockServer() {
        return (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[]{Server.class},
                (proxy, method, args) -> null
        );
    }

    @Test
    public void testProtocolFailClosedAndDomainSeparation() {
        byte[] payload = new byte[]{42, 43, 44};
        byte[] signed = AtlasBungeeProtocol.sign(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, payload);

        assertArrayEquals(payload, AtlasBungeeProtocol.verifyAndUnwrap(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, signed));
        assertNull(AtlasBungeeProtocol.verifyAndUnwrap(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_IN, signed));
        assertNull(AtlasBungeeProtocol.verifyAndUnwrap(WRONG_SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, signed));
        assertNull(AtlasBungeeProtocol.verifyAndUnwrap("", AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, signed));
        assertNull(AtlasBungeeProtocol.verifyAndUnwrap(null, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, signed));

        assertFalse(AtlasBungeeProtocol.isValidSecret("a"));
        assertFalse(AtlasBungeeProtocol.isValidSecret("123456789012345"));
        assertFalse(AtlasBungeeProtocol.isValidSecret("   short   "));
        assertNull(AtlasBungeeProtocol.verifyAndUnwrap("a", AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, signed));
        assertNull(AtlasBungeeProtocol.verifyAndUnwrap("123456789012345", AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, signed));
        assertNull(AtlasBungeeProtocol.verifyAndUnwrap("   short   ", AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, signed));

        byte[] tampered = signed.clone();
        tampered[tampered.length - 1] ^= 0x01;
        assertNull(AtlasBungeeProtocol.verifyAndUnwrap(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, tampered));
    }

    @Test
    public void testEncodeModsResponseTruncatesToMaxBodyBytes() throws IOException {
        Map<String, String> oversizedMods = new LinkedHashMap<>();
        String longVersion = "1.0.0-".repeat(20);
        for (int i = 0; i < 400; i++) {
            oversizedMods.put("mod_number_" + i + "_" + longVersion, longVersion);
        }

        UUID uuid = UUID.randomUUID();
        byte[] encoded = AtlasBungeeProtocol.encodeModsResponse(uuid, oversizedMods);
        assertTrue(encoded.length <= AtlasBungeeProtocol.MAX_BODY_BYTES);

        byte[] signed = AtlasBungeeProtocol.sign(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_IN, encoded);
        assertTrue(signed.length <= AtlasBungeeProtocol.MAX_ENVELOPE_BYTES);

        byte[] unwrapped = AtlasBungeeProtocol.verifyAndUnwrap(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_IN, signed);
        assertNotNull(unwrapped);

        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(unwrapped));
        assertEquals("mods", dis.readUTF());
        assertEquals(uuid, new UUID(dis.readLong(), dis.readLong()));
        assertTrue(dis.readBoolean());
        int count = dis.readInt();
        assertTrue(count > 0 && count < oversizedMods.size());
        for (int i = 0; i < count; i++) {
            dis.readUTF();
            dis.readUTF();
        }
        assertEquals(0, dis.available());
    }

    @Test
    public void testParseModDataHandlesMalformedAndNullPayloads() {
        assertTrue(JoinListener.parseModData(null).getMods().isEmpty());
        assertTrue(JoinListener.parseModData(new byte[]{}).getMods().isEmpty());
        assertTrue(JoinListener.parseModData(new byte[]{2, 0, -1}).getMods().isEmpty());
        assertTrue(JoinListener.parseModData(new byte[]{2, 0, 50, 'a'}).getMods().isEmpty());

        byte[] valid = new byte[]{2, 0, 3, 'f', 'o', 'o', 3, '1', '.', '0'};
        ModData parsed = JoinListener.parseModData(valid);
        assertEquals("1.0", parsed.getModsMap().get("foo"));
    }

    @Test
    public void testPlayerSentAtlasMessagesAreCancelledAndIgnored() throws IOException {
        RecordingActions actions = new RecordingActions();
        AtlasMsgListener listener = new AtlasMsgListener(() -> SECRET, actions);
        ProxiedPlayer player = mockPlayer();

        // Even if payload happens to be validly signed, a player sender must NEVER be trusted.
        ByteArrayOutputStream cmd = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(cmd);
        dos.writeUTF("commandBungee");
        dos.writeUTF("op attacker");
        byte[] signedCmd = AtlasBungeeProtocol.sign(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, cmd.toByteArray());

        PluginMessageEvent e1 = new PluginMessageEvent(player, mockServer(), "atlas:out", signedCmd);
        listener.onEvent(e1);
        assertTrue(e1.isCancelled());

        PluginMessageEvent e2 = new PluginMessageEvent(player, mockServer(), "atlas:out", FAKE_SERIALIZED_OBJECT);
        listener.onEvent(e2);
        assertTrue(e2.isCancelled());

        PluginMessageEvent e3 = new PluginMessageEvent(player, mockServer(), "atlas:in", FAKE_SERIALIZED_OBJECT);
        listener.onEvent(e3);
        assertTrue(e3.isCancelled());

        PluginMessageEvent e4 = new PluginMessageEvent(player, mockServer(), "atlas:foo", new byte[]{1, 2, 3});
        listener.onEvent(e4);
        assertTrue(e4.isCancelled());

        assertEquals(0, actions.totalSideEffects());
    }

    @Test
    public void testServerSentUnsignedWrongSecretAndEmptySecretRejected() throws IOException {
        Server server = mockServer();

        ByteArrayOutputStream cmd = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(cmd);
        dos.writeUTF("commandBungee");
        dos.writeUTF("say hi");
        byte[] rawCmd = cmd.toByteArray();
        byte[] wrongSigned = AtlasBungeeProtocol.sign(WRONG_SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, rawCmd);
        byte[] validSigned = AtlasBungeeProtocol.sign(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, rawCmd);

        RecordingActions actions = new RecordingActions();
        AtlasMsgListener listener = new AtlasMsgListener(() -> SECRET, actions);

        PluginMessageEvent e1 = new PluginMessageEvent(server, mockPlayer(), "atlas:out", rawCmd);
        listener.onEvent(e1);
        assertTrue(e1.isCancelled());

        PluginMessageEvent e2 = new PluginMessageEvent(server, mockPlayer(), "atlas:out", wrongSigned);
        listener.onEvent(e2);
        assertTrue(e2.isCancelled());

        PluginMessageEvent e3 = new PluginMessageEvent(server, mockPlayer(), "atlas:out", FAKE_SERIALIZED_OBJECT);
        listener.onEvent(e3);
        assertTrue(e3.isCancelled());

        assertEquals(0, actions.totalSideEffects());

        // Empty configured secret fails closed even for validly signed message
        RecordingActions noSecretActions = new RecordingActions();
        AtlasMsgListener noSecretListener = new AtlasMsgListener(() -> "", noSecretActions);
        PluginMessageEvent e4 = new PluginMessageEvent(server, mockPlayer(), "atlas:out", validSigned);
        noSecretListener.onEvent(e4);
        assertTrue(e4.isCancelled());
        assertEquals(0, noSecretActions.totalSideEffects());
    }

    @Test
    public void testServerSentAuthenticatedOperationsWork() throws IOException {
        RecordingActions actions = new RecordingActions();
        AtlasMsgListener listener = new AtlasMsgListener(() -> SECRET, actions);
        Server server = mockServer();

        // heartbeat with reloadChannels=true
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(hb);
        dos.writeUTF("heartbeat");
        dos.writeBoolean(true);
        PluginMessageEvent hbEvent = new PluginMessageEvent(server, mockPlayer(), "atlas:out",
                AtlasBungeeProtocol.sign(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, hb.toByteArray()));
        listener.onEvent(hbEvent);
        assertTrue(hbEvent.isCancelled());
        assertEquals(1, actions.reloadCount.get());
        assertEquals("atlas:in", actions.lastChannel.get());
        byte[] hbResp = AtlasBungeeProtocol.verifyAndUnwrap(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_IN, actions.lastData.get());
        assertNotNull(hbResp);
        assertEquals("heartbeat", new DataInputStream(new ByteArrayInputStream(hbResp)).readUTF());

        // broadcastMsg
        ByteArrayOutputStream bc = new ByteArrayOutputStream();
        dos = new DataOutputStream(bc);
        dos.writeUTF("broadcastMsg");
        dos.writeUTF("hello all");
        dos.writeUTF("");
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), "atlas:out",
                AtlasBungeeProtocol.sign(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, bc.toByteArray())));
        assertEquals(Collections.singletonList("hello all"), actions.broadcasts);

        // commandBungee
        ByteArrayOutputStream cmd = new ByteArrayOutputStream();
        dos = new DataOutputStream(cmd);
        dos.writeUTF("commandBungee");
        dos.writeUTF("glist");
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), "atlas:out",
                AtlasBungeeProtocol.sign(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, cmd.toByteArray())));
        assertEquals(Collections.singletonList("glist"), actions.commands);

        // version
        UUID uuid = UUID.randomUUID();
        User user = actions.getUser(uuid);
        user.version = 758;
        user.brand = "fabric";
        user.legacy = false;
        ByteArrayOutputStream verReq = new ByteArrayOutputStream();
        dos = new DataOutputStream(verReq);
        dos.writeUTF("version");
        dos.writeLong(uuid.getMostSignificantBits());
        dos.writeLong(uuid.getLeastSignificantBits());
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), "atlas:out",
                AtlasBungeeProtocol.sign(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, verReq.toByteArray())));
        byte[] verResp = AtlasBungeeProtocol.verifyAndUnwrap(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_IN, actions.lastData.get());
        assertNotNull(verResp);
        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(verResp));
        assertEquals("version", dis.readUTF());
        assertTrue(dis.readBoolean());
        assertEquals(758, dis.readInt());
        assertEquals(uuid, new UUID(dis.readLong(), dis.readLong()));
        assertEquals("fabric", dis.readUTF());
        assertFalse(dis.readBoolean());

        // mods
        user.modData = new ModData(Collections.singletonMap("optifine", "HD_U_I5"));
        ByteArrayOutputStream modsReq = new ByteArrayOutputStream();
        dos = new DataOutputStream(modsReq);
        dos.writeUTF("mods");
        dos.writeLong(uuid.getMostSignificantBits());
        dos.writeLong(uuid.getLeastSignificantBits());
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), "atlas:out",
                AtlasBungeeProtocol.sign(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, modsReq.toByteArray())));
        byte[] modsResp = AtlasBungeeProtocol.verifyAndUnwrap(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_IN, actions.lastData.get());
        assertNotNull(modsResp);
        dis = new DataInputStream(new ByteArrayInputStream(modsResp));
        assertEquals("mods", dis.readUTF());
        assertEquals(uuid, new UUID(dis.readLong(), dis.readLong()));
        assertTrue(dis.readBoolean());
        assertEquals(1, dis.readInt());
        assertEquals("optifine", dis.readUTF());
        assertEquals("HD_U_I5", dis.readUTF());

        // sendObjects (re-signed on atlas:in and forwarded to named server)
        byte[] objPayload = new byte[]{1, 2, 3, 4};
        ByteArrayOutputStream sendObj = new ByteArrayOutputStream();
        dos = new DataOutputStream(sendObj);
        dos.writeUTF("sendObjects");
        dos.writeUTF("survival_override");
        dos.writeInt(objPayload.length);
        dos.write(objPayload);
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), "atlas:out",
                AtlasBungeeProtocol.sign(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, sendObj.toByteArray())));
        assertEquals("survival", actions.lastServerTarget.get());
        byte[] fwdBody = AtlasBungeeProtocol.verifyAndUnwrap(SECRET, AtlasBungeeProtocol.DOMAIN_ATLAS_IN, actions.lastData.get());
        assertNotNull(fwdBody);
        dis = new DataInputStream(new ByteArrayInputStream(fwdBody));
        assertEquals("sendObjects", dis.readUTF());
        assertEquals("survival_override", dis.readUTF());
        assertEquals(4, dis.readInt());
        byte[] forwarded = new byte[4];
        dis.readFully(forwarded);
        assertArrayEquals(objPayload, forwarded);
    }
}
