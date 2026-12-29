package cc.funkemunky.bungee.listeners;

import cc.funkemunky.bungee.AtlasBungee;
import cc.funkemunky.bungee.data.user.User;
import cc.funkemunky.bungee.utils.AtlasBungeeProtocol;
import cc.funkemunky.bungee.utils.Color;
import cc.funkemunky.bungee.utils.asm.Init;
import net.md_5.bungee.BungeeCord;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.PluginMessageEvent;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.event.EventHandler;
import net.md_5.bungee.event.EventPriority;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;

@Init
public class AtlasMsgListener implements Listener {
    private static final int MAX_BRAND_BYTES = 256;

    interface ProxyActions {
        void reloadChannels();

        void sendToServer(Server server, String channel, byte[] data);

        void sendToAllServers(String channel, byte[] data);

        void sendToNamedServer(String serverName, String channel, byte[] data);

        void broadcast(String message);

        void broadcastWithPermission(String message, String permission);

        User getOrCreateUser(UUID uuid);

        User getExistingUser(UUID uuid);

        boolean isCommandAllowed(String originServer);

        void dispatchConsoleCommand(String originServer, String command);
    }

    private static final ProxyActions DEFAULT_ACTIONS = new ProxyActions() {
        @Override
        public void reloadChannels() {
            // Channels are registered once at proxy startup; never unregister on live Netty threads.
        }

        @Override
        public void sendToServer(Server server, String channel, byte[] data) {
            server.sendData(channel, data);
        }

        @Override
        public void sendToAllServers(String channel, byte[] data) {
            for (ServerInfo info : ProxyServer.getInstance().getServers().values()) {
                info.sendData(channel, data);
            }
        }

        @Override
        public void sendToNamedServer(String serverName, String channel, byte[] data) {
            Optional<ServerInfo> infoOptional = ProxyServer.getInstance().getServers().values()
                    .stream().filter(val -> val.getName().equalsIgnoreCase(serverName)).findFirst();
            infoOptional.ifPresent(serverInfo -> serverInfo.sendData(channel, data, true));
        }

        @Override
        public void broadcast(String message) {
            BungeeCord.getInstance().broadcast(new TextComponent(Color.translate(message)));
        }

        @Override
        public void broadcastWithPermission(String message, String permission) {
            BungeeCord.getInstance().getPlayers().stream()
                    .filter(player -> player.hasPermission(permission))
                    .forEach(player -> player.sendMessage(new TextComponent(Color.translate(message))));
        }

        @Override
        public User getOrCreateUser(UUID uuid) {
            return User.getUser(uuid);
        }

        @Override
        public User getExistingUser(UUID uuid) {
            return User.getExistingUser(uuid);
        }

        @Override
        public boolean isCommandAllowed(String originServer) {
            return AtlasBungee.INSTANCE != null && AtlasBungee.INSTANCE.isCommandServerAllowed(originServer);
        }

        @Override
        public void dispatchConsoleCommand(String originServer, String command) {
            if (AtlasBungee.INSTANCE != null) {
                AtlasBungee.INSTANCE.getLogger().log(Level.INFO,
                        "Dispatching remote console command from server '" + originServer + "': " + command);
            }
            ProxyServer.getInstance().getPluginManager()
                    .dispatchCommand(BungeeCord.getInstance().getConsole(), command);
        }
    };

    private final Supplier<String> secretSupplier;
    private final ProxyActions actions;

    public AtlasMsgListener() {
        this(() -> AtlasBungee.INSTANCE != null ? AtlasBungee.INSTANCE.getSecret() : "", DEFAULT_ACTIONS);

        BungeeCord.getInstance().registerChannel(AtlasBungee.INSTANCE.outChannel);
        BungeeCord.getInstance().registerChannel(AtlasBungee.INSTANCE.inChannel);

        if (AtlasBungee.INSTANCE.hasSecret()) {
            try {
                byte[] signedHeartbeat = AtlasBungeeProtocol.sign(
                        AtlasBungee.INSTANCE.getSecret(),
                        AtlasBungeeProtocol.DOMAIN_ATLAS_IN,
                        AtlasBungeeProtocol.encodeHeartbeatResponse());

                ProxyServer.getInstance().getServers().values()
                        .forEach(si -> si.sendData(AtlasBungee.INSTANCE.outChannel, signedHeartbeat, true));
            } catch (IOException | IllegalArgumentException e) {
                e.printStackTrace();
            }
        }
    }

    AtlasMsgListener(Supplier<String> secretSupplier, ProxyActions actions) {
        this.secretSupplier = secretSupplier;
        this.actions = actions;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEvent(PluginMessageEvent event) {
        String tag = event.getTag();
        if (tag == null) {
            return;
        }

        if (tag.equalsIgnoreCase("MC|Brand") || tag.equalsIgnoreCase("minecraft:brand")) {
            if (event.getSender() instanceof ProxiedPlayer) {
                byte[] data = event.getData();
                if (data == null || data.length > MAX_BRAND_BYTES) {
                    return;
                }
                String brand = new String(data, StandardCharsets.UTF_8);

                ProxiedPlayer player = (ProxiedPlayer) event.getSender();
                User user = actions.getOrCreateUser(player.getUniqueId());
                if (user != null) {
                    user.brand = brand;
                    user.legacy = !tag.contains(":");
                }
            }
            return;
        }

        String lowerTag = tag.toLowerCase(Locale.ROOT);
        if (!lowerTag.startsWith("atlas:")) {
            return;
        }

        // Never forward any atlas:* plugin message between players and backend servers.
        event.setCancelled(true);

        if (!(event.getSender() instanceof Server)) {
            return;
        }

        if (!lowerTag.equals("atlas:out")) {
            return;
        }

        String secret = secretSupplier.get();
        byte[] verified = AtlasBungeeProtocol.verifyAndUnwrap(
                secret, AtlasBungeeProtocol.DOMAIN_ATLAS_OUT, event.getData());
        if (verified == null) {
            return;
        }

        Server senderServer = (Server) event.getSender();
        try {
            ByteArrayInputStream bis = new ByteArrayInputStream(verified);
            DataInputStream inputStream = new DataInputStream(bis);

            String type = inputStream.readUTF();

            switch (type) {
                case "heartbeat": {
                    if (inputStream.available() > 0 && inputStream.readBoolean()) {
                        actions.reloadChannels();
                    }

                    byte[] signed = AtlasBungeeProtocol.sign(
                            secret,
                            AtlasBungeeProtocol.DOMAIN_ATLAS_IN,
                            AtlasBungeeProtocol.encodeHeartbeatResponse());
                    actions.sendToServer(senderServer, "atlas:in", signed);
                    break;
                }
                case "sendObjects": {
                    String serverField = inputStream.readUTF();
                    int len = inputStream.readInt();
                    if (len < 0 || len > AtlasBungeeProtocol.MAX_BODY_BYTES || len > bis.available()) {
                        return;
                    }
                    byte[] objectPayload = new byte[len];
                    inputStream.readFully(objectPayload);

                    int sep = serverField.lastIndexOf('_');
                    if (sep <= 0) {
                        return;
                    }
                    String server = serverField.substring(0, sep);

                    byte[] forwardPayload = AtlasBungeeProtocol.encodeSendObjectsForward(serverField, objectPayload);
                    byte[] signed = AtlasBungeeProtocol.sign(
                            secret,
                            AtlasBungeeProtocol.DOMAIN_ATLAS_IN,
                            forwardPayload);

                    if (server.equalsIgnoreCase("all")) {
                        actions.sendToAllServers("atlas:in", signed);
                    } else {
                        actions.sendToNamedServer(server, "atlas:in", signed);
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
                    User user = actions.getExistingUser(uuid);
                    if (user == null || user.version <= 0) {
                        return;
                    }

                    byte[] response = AtlasBungeeProtocol.encodeVersionResponse(
                            uuid, user.version, user.brand != null ? user.brand : "", user.legacy);
                    byte[] signed = AtlasBungeeProtocol.sign(
                            secret,
                            AtlasBungeeProtocol.DOMAIN_ATLAS_IN,
                            response);
                    actions.sendToServer(senderServer, "atlas:in", signed);
                    break;
                }
                case "mods": {
                    UUID uuid = new UUID(inputStream.readLong(), inputStream.readLong());
                    User user = actions.getExistingUser(uuid);
                    if (user == null) {
                        return;
                    }

                    byte[] response = AtlasBungeeProtocol.encodeModsResponse(
                            uuid, user.modData != null ? user.modData.getModsMap() : null);
                    byte[] signed = AtlasBungeeProtocol.sign(
                            secret,
                            AtlasBungeeProtocol.DOMAIN_ATLAS_IN,
                            response);
                    actions.sendToServer(senderServer, "atlas:in", signed);
                    break;
                }
                case "commandBungee": {
                    String command = inputStream.readUTF();
                    if (command.trim().isEmpty()) {
                        return;
                    }
                    String originServer = senderServer.getInfo() != null
                            ? senderServer.getInfo().getName()
                            : "unknown";
                    if (!actions.isCommandAllowed(originServer)) {
                        if (AtlasBungee.INSTANCE != null) {
                            AtlasBungee.INSTANCE.getLogger().log(Level.WARNING,
                                    "Blocked commandBungee from server '" + originServer
                                            + "'. Set 'allowRemoteCommands: true' (and check 'allowedCommandServers') in plugins/AtlasBungee/config.yml to allow.");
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
            // Malformed or oversized authenticated payload; drop without spamming logs.
        }
    }
}
