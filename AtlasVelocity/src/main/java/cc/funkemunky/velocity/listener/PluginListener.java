package cc.funkemunky.velocity.listener;

import cc.funkemunky.velocity.AtlasVelocity;
import cc.funkemunky.velocity.AtlasVelocityProtocol;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.util.ModInfo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;

public class PluginListener {
    static final class PlayerInfo {
        final int version;
        final String brand;
        final boolean legacy;
        final Map<String, String> mods;

        PlayerInfo(int version, String brand, boolean legacy, Map<String, String> mods) {
            this.version = version;
            this.brand = brand;
            this.legacy = legacy;
            this.mods = mods;
        }
    }

    interface VelocityProxyActions {
        void reloadChannels();

        void sendToServer(ServerConnection server, ChannelIdentifier channel, byte[] data);

        void sendToAllServers(ChannelIdentifier channel, byte[] data);

        void sendToNamedServer(String serverName, ChannelIdentifier channel, byte[] data);

        void broadcast(String message);

        void broadcastWithPermission(String message, String permission);

        PlayerInfo findPlayerInfo(UUID uuid);

        boolean isCommandAllowed(String originServer);

        void dispatchConsoleCommand(String originServer, String command);
    }

    private static Component formatLegacy(String message) {
        if (message == null) {
            return Component.empty();
        }
        return LegacyComponentSerializer.legacyAmpersand().deserialize(message.replace('§', '&'));
    }

    private static final VelocityProxyActions DEFAULT_ACTIONS = new VelocityProxyActions() {
        @Override
        public void reloadChannels() {
            // Channels are registered once at proxy startup; never unregister on live Netty threads.
        }

        @Override
        public void sendToServer(ServerConnection server, ChannelIdentifier channel, byte[] data) {
            server.sendPluginMessage(channel, data);
        }

        @Override
        public void sendToAllServers(ChannelIdentifier channel, byte[] data) {
            ProxyServer proxy = AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getServer() : null;
            if (proxy == null) {
                return;
            }
            for (RegisteredServer registeredServer : proxy.getAllServers()) {
                registeredServer.sendPluginMessage(channel, data);
            }
        }

        @Override
        public void sendToNamedServer(String serverName, ChannelIdentifier channel, byte[] data) {
            ProxyServer proxy = AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getServer() : null;
            if (proxy == null || serverName == null) {
                return;
            }
            Optional<RegisteredServer> found = proxy.getAllServers().stream()
                    .filter(val -> val.getServerInfo().getName().equalsIgnoreCase(serverName))
                    .findFirst();
            found.ifPresent(server -> server.sendPluginMessage(channel, data));
        }

        @Override
        public void broadcast(String message) {
            ProxyServer proxy = AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getServer() : null;
            if (proxy == null) {
                return;
            }
            Component component = formatLegacy(message);
            for (Player player : proxy.getAllPlayers()) {
                player.sendMessage(component);
            }
        }

        @Override
        public void broadcastWithPermission(String message, String permission) {
            ProxyServer proxy = AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getServer() : null;
            if (proxy == null) {
                return;
            }
            Component component = formatLegacy(message);
            for (Player player : proxy.getAllPlayers()) {
                if (player.hasPermission(permission)) {
                    player.sendMessage(component);
                }
            }
        }

        @Override
        public PlayerInfo findPlayerInfo(UUID uuid) {
            ProxyServer proxy = AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getServer() : null;
            if (proxy == null || uuid == null) {
                return null;
            }
            Optional<Player> opt = proxy.getPlayer(uuid);
            if (!opt.isPresent()) {
                return null;
            }
            Player player = opt.get();
            int protocol = player.getProtocolVersion() != null ? player.getProtocolVersion().getProtocol() : -1;
            String brand = player.getClientBrand() != null ? player.getClientBrand() : "";
            boolean legacy = protocol >= 0 && protocol < 393;
            Map<String, String> mods = null;
            Optional<ModInfo> modInfoOpt = player.getModInfo();
            if (modInfoOpt.isPresent() && modInfoOpt.get().getMods() != null) {
                Map<String, String> parsed = new HashMap<>();
                int count = 0;
                for (ModInfo.Mod mod : modInfoOpt.get().getMods()) {
                    if (count >= AtlasVelocityProtocol.MAX_MODS) {
                        break;
                    }
                    if (mod.getId() != null) {
                        parsed.put(mod.getId(), mod.getVersion() != null ? mod.getVersion() : "");
                        count++;
                    }
                }
                mods = Collections.unmodifiableMap(parsed);
            }
            return new PlayerInfo(protocol, brand, legacy, mods);
        }

        @Override
        public boolean isCommandAllowed(String originServer) {
            return AtlasVelocity.INSTANCE != null && AtlasVelocity.INSTANCE.isCommandServerAllowed(originServer);
        }

        @Override
        public void dispatchConsoleCommand(String originServer, String command) {
            if (AtlasVelocity.INSTANCE == null || AtlasVelocity.INSTANCE.getServer() == null) {
                return;
            }
            AtlasVelocity.INSTANCE.getLogger().log(Level.INFO,
                    "Dispatching remote console command from server '" + originServer + "': " + command);
            ProxyServer proxy = AtlasVelocity.INSTANCE.getServer();
            proxy.getCommandManager().executeAsync(proxy.getConsoleCommandSource(), command);
        }
    };

    private final Supplier<String> secretSupplier;
    private final Supplier<ChannelIdentifier> incomingSupplier;
    private final Supplier<ChannelIdentifier> outgoingSupplier;
    private final VelocityProxyActions actions;

    public PluginListener() {
        this(
                () -> AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getSecret() : "",
                () -> AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getIncoming() : null,
                () -> AtlasVelocity.INSTANCE != null ? AtlasVelocity.INSTANCE.getOutgoing() : null,
                DEFAULT_ACTIONS
        );
    }

    PluginListener(Supplier<String> secretSupplier, ChannelIdentifier incoming, ChannelIdentifier outgoing, Runnable reloadChannels) {
        this(secretSupplier, () -> incoming, () -> outgoing, new VelocityProxyActions() {
            @Override
            public void reloadChannels() {
                if (reloadChannels != null) {
                    reloadChannels.run();
                }
            }

            @Override
            public void sendToServer(ServerConnection server, ChannelIdentifier channel, byte[] data) {
                server.sendPluginMessage(channel, data);
            }

            @Override
            public void sendToAllServers(ChannelIdentifier channel, byte[] data) {
            }

            @Override
            public void sendToNamedServer(String serverName, ChannelIdentifier channel, byte[] data) {
            }

            @Override
            public void broadcast(String message) {
            }

            @Override
            public void broadcastWithPermission(String message, String permission) {
            }

            @Override
            public PlayerInfo findPlayerInfo(UUID uuid) {
                return null;
            }

            @Override
            public boolean isCommandAllowed(String originServer) {
                return false;
            }

            @Override
            public void dispatchConsoleCommand(String originServer, String command) {
            }
        });
    }

    PluginListener(
            Supplier<String> secretSupplier,
            ChannelIdentifier incoming,
            ChannelIdentifier outgoing,
            VelocityProxyActions actions
    ) {
        this(secretSupplier, () -> incoming, () -> outgoing, actions);
    }

    private PluginListener(
            Supplier<String> secretSupplier,
            Supplier<ChannelIdentifier> incomingSupplier,
            Supplier<ChannelIdentifier> outgoingSupplier,
            VelocityProxyActions actions
    ) {
        this.secretSupplier = secretSupplier;
        this.incomingSupplier = incomingSupplier;
        this.outgoingSupplier = outgoingSupplier;
        this.actions = actions;
    }

    @Subscribe(order = PostOrder.FIRST)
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
                        actions.reloadChannels();
                    }

                    byte[] signed = AtlasVelocityProtocol.sign(
                            secret,
                            AtlasVelocityProtocol.DOMAIN_ATLAS_IN,
                            AtlasVelocityProtocol.encodeHeartbeatResponse());
                    actions.sendToServer(sourceServer, outgoing, signed);
                    break;
                }
                case "sendObjects": {
                    String serverField = inputStream.readUTF();
                    int len = inputStream.readInt();
                    if (len < 0 || len > AtlasVelocityProtocol.MAX_BODY_BYTES || len > bis.available()) {
                        return;
                    }
                    byte[] objectPayload = new byte[len];
                    inputStream.readFully(objectPayload);

                    int sep = serverField.lastIndexOf('_');
                    if (sep <= 0) {
                        return;
                    }
                    String targetServer = serverField.substring(0, sep);

                    byte[] forwardPayload = AtlasVelocityProtocol.encodeSendObjectsForward(serverField, objectPayload);
                    byte[] signed = AtlasVelocityProtocol.sign(
                            secret,
                            AtlasVelocityProtocol.DOMAIN_ATLAS_IN,
                            forwardPayload);

                    if (targetServer.equalsIgnoreCase("all")) {
                        actions.sendToAllServers(outgoing, signed);
                    } else {
                        actions.sendToNamedServer(targetServer, outgoing, signed);
                    }
                    break;
                }
                case "broadcastMsg": {
                    String message = inputStream.readUTF();
                    String permission = inputStream.readUTF();

                    if (permission.isEmpty()) {
                        actions.broadcast(message);
                    } else {
                        actions.broadcastWithPermission(message, permission);
                    }
                    break;
                }
                case "version": {
                    UUID uuid = new UUID(inputStream.readLong(), inputStream.readLong());
                    PlayerInfo info = actions.findPlayerInfo(uuid);
                    if (info == null || info.version <= 0) {
                        return;
                    }

                    byte[] response = AtlasVelocityProtocol.encodeVersionResponse(
                            uuid, info.version, info.brand != null ? info.brand : "", info.legacy);
                    byte[] signed = AtlasVelocityProtocol.sign(
                            secret,
                            AtlasVelocityProtocol.DOMAIN_ATLAS_IN,
                            response);
                    actions.sendToServer(sourceServer, outgoing, signed);
                    break;
                }
                case "mods": {
                    UUID uuid = new UUID(inputStream.readLong(), inputStream.readLong());
                    PlayerInfo info = actions.findPlayerInfo(uuid);
                    if (info == null) {
                        return;
                    }

                    byte[] response = AtlasVelocityProtocol.encodeModsResponse(uuid, info.mods);
                    byte[] signed = AtlasVelocityProtocol.sign(
                            secret,
                            AtlasVelocityProtocol.DOMAIN_ATLAS_IN,
                            response);
                    actions.sendToServer(sourceServer, outgoing, signed);
                    break;
                }
                case "commandBungee": {
                    String command = inputStream.readUTF();
                    if (command.trim().isEmpty()) {
                        return;
                    }
                    String originServer = sourceServer.getServerInfo() != null
                            ? sourceServer.getServerInfo().getName()
                            : "unknown";
                    if (!actions.isCommandAllowed(originServer)) {
                        if (AtlasVelocity.INSTANCE != null) {
                            AtlasVelocity.INSTANCE.getLogger().log(Level.WARNING,
                                    "Blocked commandBungee from server '" + originServer
                                            + "'. Set allowRemoteCommands=true (and check allowedCommandServers) in AtlasVelocity config.properties to allow.");
                        }
                        return;
                    }
                    actions.dispatchConsoleCommand(originServer, command);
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
