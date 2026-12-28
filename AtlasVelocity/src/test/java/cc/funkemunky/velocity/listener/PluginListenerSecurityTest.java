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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class PluginListenerSecurityTest {
    private static final String SECRET = "test-shared-secret-value-0123456789";
    private static final String WRONG_SECRET = "wrong-shared-secret-value-9876543210";
    private static final ChannelIdentifier INCOMING = MinecraftChannelIdentifier.create("atlas", "out");
    private static final ChannelIdentifier OUTGOING = MinecraftChannelIdentifier.create("atlas", "in");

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

        assertEquals(0, reloads.get());
        assertNull(sentChannel.get());
        assertNull(sentData.get());
    }

    @Test
    public void testServerUnsignedRejectedAndSignedHeartbeatRepliesToServer() throws IOException {
        AtomicInteger reloads = new AtomicInteger();
        AtomicReference<ChannelIdentifier> sentChannel = new AtomicReference<>();
        AtomicReference<byte[]> sentData = new AtomicReference<>();
        PluginListener listener = new PluginListener(() -> SECRET, INCOMING, OUTGOING, reloads::incrementAndGet);
        ServerConnection server = mockServer(sentChannel, sentData);

        byte[] hb = heartbeatPayload(true);

        // Unsigned rejected
        PluginMessageEvent unsigned = new PluginMessageEvent(server, mockPlayer(), INCOMING, hb);
        listener.onEvent(unsigned);
        assertEquals(PluginMessageEvent.ForwardResult.handled(), unsigned.getResult());
        assertEquals(0, reloads.get());
        assertNull(sentData.get());

        // Valid signed accepted and replies to server on OUTGOING with DOMAIN_ATLAS_IN
        byte[] signed = AtlasVelocityProtocol.sign(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, hb);
        PluginMessageEvent valid = new PluginMessageEvent(server, mockPlayer(), INCOMING, signed);
        listener.onEvent(valid);
        assertEquals(PluginMessageEvent.ForwardResult.handled(), valid.getResult());
        assertEquals(1, reloads.get());
        assertEquals(OUTGOING, sentChannel.get());
        byte[] reply = AtlasVelocityProtocol.verifyAndUnwrap(SECRET, AtlasVelocityProtocol.DOMAIN_ATLAS_IN, sentData.get());
        assertNotNull(reply);
        assertEquals("heartbeat", new DataInputStream(new ByteArrayInputStream(reply)).readUTF());
    }

    private static byte[] heartbeatPayload(boolean reload) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeUTF("heartbeat");
        dos.writeBoolean(reload);
        return baos.toByteArray();
    }
}
