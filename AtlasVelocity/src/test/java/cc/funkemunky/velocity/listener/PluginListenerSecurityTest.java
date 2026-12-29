package cc.funkemunky.velocity.listener;

import cc.funkemunky.velocity.AtlasVelocityProtocol;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class PluginListenerSecurityTest {
    private static final String SECRET = "test-shared-secret-value-0123456789";
    private static final String WRONG_SECRET = "wrong-shared-secret-value-9876543210";
    private static final ChannelIdentifier INCOMING = MinecraftChannelIdentifier.create("atlas", "out");
    private static final ChannelIdentifier OUTGOING = MinecraftChannelIdentifier.create("atlas", "in");

    private static final class RecordingActions implements PluginListener.VelocityProxyActions {
        final AtomicInteger reloadCount = new AtomicInteger();
        final AtomicBoolean commandsAllowed = new AtomicBoolean(false);
        final List<String> commands = new ArrayList<>();
        final List<String> broadcasts = new ArrayList<>();
        final List<String> permBroadcasts = new ArrayList<>();
        final AtomicReference<ChannelIdentifier> lastChannel = new AtomicReference<>();
        final AtomicReference<byte[]> lastData = new AtomicReference<>();
        final AtomicReference<String> lastServerTarget = new AtomicReference<>();
        final AtomicInteger allServerSends = new AtomicInteger();
        final Map<UUID, PluginListener.PlayerInfo> players = new ConcurrentHashMap<>();

        @Override
        public void reloadChannels() {
            reloadCount.incrementAndGet();
        }

        @Override
        public void sendToServer(ServerConnection server, ChannelIdentifier channel, byte[] data) {
            lastChannel.set(channel);
            lastData.set(data);
        }

        @Override
        public void sendToAllServers(ChannelIdentifier channel, byte[] data) {
            allServerSends.incrementAndGet();
            lastChannel.set(channel);
            lastData.set(data);
        }

        @Override
        public void sendToNamedServer(String serverName, ChannelIdentifier channel, byte[] data) {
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
        public PluginListener.PlayerInfo findPlayerInfo(UUID uuid) {
            return players.get(uuid);
        }

        @Override
        public boolean isCommandAllowed(String originServer) {
            return commandsAllowed.get();
        }

        @Override
        public void dispatchConsoleCommand(String originServer, String command) {
            commands.add(originServer + ":" + command);
        }
    }

    private static Player mockPlayer() {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> null
        );
    }

    private static ServerConnection mockServer(AtomicReference<ChannelIdentifier> sentChannel, AtomicReference<byte[]> sentData) {
        return (ServerConnection) Proxy.newProxyInstance(
                ServerConnection.class.getClassLoader(),
                new Class<?>[]{ServerConnection.class},
                (proxy, method, args) -> {
                    if ("sendPluginMessage".equals(method.getName())) {
                        sentChannel.set((ChannelIdentifier) args[0]);
                        sentData.set((byte[]) args[1]);
                        return true;
                    }
                    return null;
                }
        );
    }

    @Test
    public void testProtocolFailClosedAndDomainSeparation() {
        byte[] payload = new byte[]{7, 8, 9};
        byte[] signed = AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, payload);

        assertArrayEquals(payload, AtlasVelocityProtocol.verifyAndUnwrap(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, signed));
        assertNull(AtlasVelocityProtocol.verifyAndUnwrap(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_IN, signed));
        assertNull(AtlasVelocityProtocol.verifyAndUnwrap(WRONG_SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, signed));
        assertNull(AtlasVelocityProtocol.verifyAndUnwrap("", AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, signed));
        assertNull(AtlasVelocityProtocol.verifyAndUnwrap(null, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, signed));

        assertFalse(AtlasVelocityProtocol.isValidSecret("a"));
        assertFalse(AtlasVelocityProtocol.isValidSecret("123456789012345"));
        assertFalse(AtlasVelocityProtocol.isValidSecret("   short   "));
        assertNull(AtlasVelocityProtocol.verifyAndUnwrap("a", AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, signed));
        assertNull(AtlasVelocityProtocol.verifyAndUnwrap("123456789012345", AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, signed));
        assertNull(AtlasVelocityProtocol.verifyAndUnwrap("   short   ", AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, signed));
    }

    @Test
    public void testGoldenVectorCrossModuleParity() throws IOException {
        String secret = "golden-vector-secret-0123456789abcdef";
        byte[] payload = AtlasVelocityProtocol.encodeHeartbeatResponse();
        byte[] envelope = AtlasVelocityProtocol.sign(secret, AtlasVelocityProtocol.DOMAIN_ATLAS_IN, payload);
        String macHex = bytesToHex(Arrays.copyOfRange(envelope, AtlasVelocityProtocol.MAGIC.length, AtlasVelocityProtocol.HEADER_LENGTH));
        assertEquals("c771a9e88253de2d68cd842450f4773f11cb5e4111119fdc953532df4d0707da", macHex);
    }

    @Test
    public void testPlayerSentAtlasMessagesAreHandledAndIgnored() throws IOException {
        AtomicInteger reloads = new AtomicInteger();
        AtomicReference<ChannelIdentifier> sentChannel = new AtomicReference<>();
        AtomicReference<byte[]> sentData = new AtomicReference<>();
        PluginListener listener = new PluginListener(() -> SECRET, INCOMING, OUTGOING, reloads::incrementAndGet);

        byte[] hb = heartbeatPayload(true);
        byte[] signed = AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, hb);

        PluginMessageEvent outEvent = new PluginMessageEvent(mockPlayer(), mockServer(sentChannel, sentData), INCOMING, signed);
        listener.onEvent(outEvent);
        assertEquals(PluginMessageEvent.ForwardResult.handled(), outEvent.getResult());

        PluginMessageEvent inEvent = new PluginMessageEvent(mockPlayer(), mockServer(sentChannel, sentData), OUTGOING, signed);
        listener.onEvent(inEvent);
        assertEquals(PluginMessageEvent.ForwardResult.handled(), inEvent.getResult());

        PluginMessageEvent otherAtlas = new PluginMessageEvent(mockPlayer(), mockServer(sentChannel, sentData),
                MinecraftChannelIdentifier.create("atlas", "foo"), signed);
        listener.onEvent(otherAtlas);
        assertEquals(PluginMessageEvent.ForwardResult.handled(), otherAtlas.getResult());

        assertEquals(0, reloads.get());
        assertNull(sentChannel.get());
        assertNull(sentData.get());
    }

    @Test
    public void testServerUnsignedCrossDomainAndEmptySecretRejected() throws IOException {
        AtomicReference<ChannelIdentifier> sentChannel = new AtomicReference<>();
        AtomicReference<byte[]> sentData = new AtomicReference<>();
        ServerConnection server = mockServer(sentChannel, sentData);
        RecordingActions actions = new RecordingActions();
        PluginListener listener = new PluginListener(() -> SECRET, INCOMING, OUTGOING, actions);

        byte[] hb = heartbeatPayload(true);

        // Unsigned rejected
        PluginMessageEvent unsigned = new PluginMessageEvent(server, mockPlayer(), INCOMING, hb);
        listener.onEvent(unsigned);
        assertEquals(PluginMessageEvent.ForwardResult.handled(), unsigned.getResult());
        assertNull(actions.lastData.get());

        // Cross-domain replay (signed for atlas:in sent to atlas:out) rejected
        byte[] wrongDomain = AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_IN, hb);
        PluginMessageEvent replay = new PluginMessageEvent(server, mockPlayer(), INCOMING, wrongDomain);
        listener.onEvent(replay);
        assertEquals(PluginMessageEvent.ForwardResult.handled(), replay.getResult());
        assertNull(actions.lastData.get());

        // Empty configured secret fails closed even for validly signed frame
        PluginListener noSecretListener = new PluginListener(() -> "", INCOMING, OUTGOING, actions);
        byte[] validSigned = AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, hb);
        PluginMessageEvent noSecretEvent = new PluginMessageEvent(server, mockPlayer(), INCOMING, validSigned);
        noSecretListener.onEvent(noSecretEvent);
        assertEquals(PluginMessageEvent.ForwardResult.handled(), noSecretEvent.getResult());
        assertNull(actions.lastData.get());
    }

    @Test
    public void testServerAuthenticatedParityOperations() throws IOException {
        AtomicReference<ChannelIdentifier> sentChannel = new AtomicReference<>();
        AtomicReference<byte[]> sentData = new AtomicReference<>();
        ServerConnection server = mockServer(sentChannel, sentData);
        RecordingActions actions = new RecordingActions();
        PluginListener listener = new PluginListener(() -> SECRET, INCOMING, OUTGOING, actions);

        // heartbeat
        byte[] hbSigned = AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, heartbeatPayload(true));
        PluginMessageEvent hbEvent = new PluginMessageEvent(server, mockPlayer(), INCOMING, hbSigned);
        listener.onEvent(hbEvent);
        assertEquals(PluginMessageEvent.ForwardResult.handled(), hbEvent.getResult());
        assertEquals(OUTGOING, actions.lastChannel.get());
        byte[] reply = AtlasVelocityProtocol.verifyAndUnwrap(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_IN, actions.lastData.get());
        assertNotNull(reply);
        assertEquals("heartbeat", new DataInputStream(new ByteArrayInputStream(reply)).readUTF());

        // broadcastMsg global & permissioned
        ByteArrayOutputStream bc = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(bc);
        dos.writeUTF("broadcastMsg");
        dos.writeUTF("hello velocity");
        dos.writeUTF("");
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), INCOMING,
                AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, bc.toByteArray())));
        assertEquals(Collections.singletonList("hello velocity"), actions.broadcasts);

        ByteArrayOutputStream pbc = new ByteArrayOutputStream();
        dos = new DataOutputStream(pbc);
        dos.writeUTF("broadcastMsg");
        dos.writeUTF("staff msg");
        dos.writeUTF("atlas.staff");
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), INCOMING,
                AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, pbc.toByteArray())));
        assertEquals(Collections.singletonList("atlas.staff:staff msg"), actions.permBroadcasts);

        // version & mods
        UUID uuid = UUID.randomUUID();
        actions.players.put(uuid, new PluginListener.PlayerInfo(765, "fabric", false, Collections.singletonMap("sodium", "0.5.8")));

        ByteArrayOutputStream verReq = new ByteArrayOutputStream();
        dos = new DataOutputStream(verReq);
        dos.writeUTF("version");
        dos.writeLong(uuid.getMostSignificantBits());
        dos.writeLong(uuid.getLeastSignificantBits());
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), INCOMING,
                AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, verReq.toByteArray())));
        byte[] verResp = AtlasVelocityProtocol.verifyAndUnwrap(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_IN, actions.lastData.get());
        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(verResp));
        assertEquals("version", dis.readUTF());
        assertTrue(dis.readBoolean());
        assertEquals(765, dis.readInt());
        assertEquals(uuid, new UUID(dis.readLong(), dis.readLong()));
        assertEquals("fabric", dis.readUTF());
        assertFalse(dis.readBoolean());

        ByteArrayOutputStream modsReq = new ByteArrayOutputStream();
        dos = new DataOutputStream(modsReq);
        dos.writeUTF("mods");
        dos.writeLong(uuid.getMostSignificantBits());
        dos.writeLong(uuid.getLeastSignificantBits());
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), INCOMING,
                AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, modsReq.toByteArray())));
        byte[] modsResp = AtlasVelocityProtocol.verifyAndUnwrap(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_IN, actions.lastData.get());
        dis = new DataInputStream(new ByteArrayInputStream(modsResp));
        assertEquals("mods", dis.readUTF());
        assertEquals(uuid, new UUID(dis.readLong(), dis.readLong()));
        assertTrue(dis.readBoolean());
        assertEquals(1, dis.readInt());
        assertEquals("sodium", dis.readUTF());
        assertEquals("0.5.8", dis.readUTF());

        // sendObjects (mini_1_override and all_override)
        byte[] objPayload = new byte[]{1, 2, 3};
        ByteArrayOutputStream sendObj = new ByteArrayOutputStream();
        dos = new DataOutputStream(sendObj);
        dos.writeUTF("sendObjects");
        dos.writeUTF("mini_1_override");
        dos.writeInt(objPayload.length);
        dos.write(objPayload);
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), INCOMING,
                AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, sendObj.toByteArray())));
        assertEquals("mini_1", actions.lastServerTarget.get());

        ByteArrayOutputStream sendObjAll = new ByteArrayOutputStream();
        dos = new DataOutputStream(sendObjAll);
        dos.writeUTF("sendObjects");
        dos.writeUTF("all_override");
        dos.writeInt(objPayload.length);
        dos.write(objPayload);
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), INCOMING,
                AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, sendObjAll.toByteArray())));
        assertEquals(1, actions.allServerSends.get());

        // commandBungee blocked by default, allowed when enabled
        ByteArrayOutputStream cmd = new ByteArrayOutputStream();
        dos = new DataOutputStream(cmd);
        dos.writeUTF("commandBungee");
        dos.writeUTF("glist");
        byte[] signedCmd = AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, cmd.toByteArray());
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), INCOMING, signedCmd));
        assertTrue(actions.commands.isEmpty());

        actions.commandsAllowed.set(true);
        listener.onEvent(new PluginMessageEvent(server, mockPlayer(), INCOMING, signedCmd));
        assertEquals(Collections.singletonList("unknown:glist"), actions.commands);
    }

    private static byte[] heartbeatPayload(boolean reload) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeUTF("heartbeat");
        dos.writeBoolean(reload);
        return baos.toByteArray();
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
