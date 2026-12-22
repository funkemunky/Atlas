package cc.funkemunky.velocity.listener;

import cc.funkemunky.velocity.AtlasVelocity;
import cc.funkemunky.velocity.AtlasVelocityProtocol;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.function.Supplier;

public class PluginListener {
    private final Supplier<String> secretSupplier;
    private final Supplier<ChannelIdentifier> incomingSupplier;
    private final Supplier<ChannelIdentifier> outgoingSupplier;
    private final Runnable reloadChannels;

    public PluginListener() {
        this(
                () -> AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getSecret() : "",
                () -> AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getIncoming() : null,
                () -> AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getOutgoing() : null,
                () -> {
                    if (AtlasVelocity.INSTANCE != null) {
                        AtlasVelocity.INSTANCE.unregisterChannels();
                        AtlasVelocity.INSTANCE.registerChannels();
                    }
                }
        );
    }

    PluginListener(Supplier<String> secretSupplier, ChannelIdentifier incoming, ChannelIdentifier outgoing, Runnable reloadChannels) {
        this(secretSupplier, () -> incoming, () -> outgoing, reloadChannels);
    }

    private PluginListener(
            Supplier<String> secretSupplier,
            Supplier<ChannelIdentifier> incomingSupplier,
            Supplier<ChannelIdentifier> outgoingSupplier,
            Runnable reloadChannels
    ) {
        this.secretSupplier = secretSupplier;
        this.incomingSupplier = incomingSupplier;
        this.outgoingSupplier = outgoingSupplier;
        this.reloadChannels = reloadChannels;
    }

    @Subscribe
    public void onEvent(PluginMessageEvent event) {
        ChannelIdentifier identifier = event.getIdentifier();
        if (identifier == null) {
            return;
        }

        ChannelIdentifier incoming = incomingSupplier.get();
        ChannelIdentifier outgoing = outgoingSupplier.get();
        String id = identifier.getId();
        boolean isAtlasChannel = (id != null && id.toLowerCase(Locale.ROOT).startsWith("atlas:"))
                || identifier.equals(incoming)
                || identifier.equals(outgoing);
        if (!isAtlasChannel) {
            return;
        }

        // Never forward any atlas:* message between players and backend servers.
        event.setResult(PluginMessageEvent.ForwardResult.handled());

        if (!(event.getSource() instanceof ServerConnection)) {
            return;
        }
        if (incoming == null || !identifier.equals(incoming) || outgoing == null) {
            return;
        }

        String secret = secretSupplier.get();
        byte[] verified = AtlasVelocityProtocol.verifyAndUnwrap(
                secret, AtlasVelocityProtocol.DOMAIN_ATLAS_OUT, event.getData());
        if (verified == null) {
            return;
        }

        ServerConnection sourceServer = (ServerConnection) event.getSource();
        try {
            ByteArrayInputStream bis = new ByteArrayInputStream(verified);
            DataInputStream inputStream = new DataInputStream(bis);

            String type = inputStream.readUTF();

            switch (type) {
                case "heartbeat": {
                    if (inputStream.available() > 0 && inputStream.readBoolean()) {
                        reloadChannels.run();
                    }

                    byte[] signed = AtlasVelocityProtocol.sign(
                            secret,
                            AtlasVelocityProtocol.DOMAIN_ATLAS_IN,
                            AtlasVelocityProtocol.encodeHeartbeatResponse());
                    sourceServer.sendPluginMessage(outgoing, signed);
                    break;
                }
                default:
                    break;
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // Malformed authenticated payload; drop silently.
        }
    }
}
