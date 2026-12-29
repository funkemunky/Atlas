package cc.funkemunky.api.bungee;

import cc.funkemunky.api.Atlas;
import cc.funkemunky.api.bungee.events.BungeeReceiveEvent;
import cc.funkemunky.api.bungee.objects.BungeePlayer;
import cc.funkemunky.api.bungee.objects.Version;
import cc.funkemunky.api.handlers.ForgeHandler;
import cc.funkemunky.api.reflections.types.WrappedClass;
import cc.funkemunky.api.utils.RunUtils;
import cc.funkemunky.api.utils.Tuple;
import lombok.Getter;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.logging.Level;

public class BungeeManager implements PluginMessageListener {
    private static final int MAX_PENDING_MESSAGES = 256;
    private static final String BUNGEE_MAIN_CHANNEL = "bungeecord:main";

    @Getter
    private final String channelOut = "BungeeCord", channelIn = "BungeeCord";
    @Getter
    private final String atlasIn = "atlas:in", atlasOut = "atlas:out";
    @Getter
    private final Map<UUID, BungeePlayer> bungeePlayers = new HashMap<>();
    @Getter
    private final Map<UUID, Version> versionsMap = new ConcurrentHashMap<>();
    @Getter
    private boolean isBungee;
    @Getter
    private volatile boolean atlasBungeeInstalled;
    @Getter
    private final List<String> bungeeServers = Collections.synchronizedList(new ArrayList<>());
    private BukkitTask serverCheckTask;
    private volatile boolean receivedHeartbeat;
    private volatile boolean warnedMissingAtlasBungee;
    private volatile boolean expectingServersResponse;
    private volatile long lastHeartbeatReceive;
    private volatile long lastHeartbeatSent;
    private volatile long awaitingHeartbeatSince;
    private final Queue<Tuple<String, byte[]>> toSend = new ConcurrentLinkedQueue<>();
    private final String secretOverride;
    private final IncomingActionHandler actionHandler;

    interface IncomingActionHandler {
        void onReceiveObjects(Object[] objects, String channel);

        void onReceiveMods(UUID uuid, Map<String, String> mods);
    }

    private static final IncomingActionHandler DEFAULT_HANDLER = new IncomingActionHandler() {
        @Override
        public void onReceiveObjects(Object[] objects, String channel) {
            Atlas atlas = Atlas.getInstance();
            if (atlas != null && atlas.getEventManager() != null) {
                atlas.getEventManager().callEvent(new BungeeReceiveEvent(objects, channel));
            }
        }

        @Override
        public void onReceiveMods(UUID uuid, Map<String, String> mods) {
            Player pl = Bukkit.getPlayer(uuid);
            if (pl != null) {
                ForgeHandler.runBungeeModChecker(pl, mods);
            }
        }
    };

    private static boolean detectProxyMode() {
        try {
            var wrappedClass = new WrappedClass(Class.forName("org.spigotmc.SpigotConfig"));
            if (Boolean.TRUE.equals(wrappedClass.getFieldByName("bungee").get(null))) {
                return true;
            }
        } catch (Throwable ignored) {
        }

        // Paper 1.19+ Velocity modern forwarding
        try {
            Object globalConfig = Class.forName("io.papermc.paper.configuration.GlobalConfiguration")
                    .getMethod("get").invoke(null);
            if (globalConfig != null) {
                Object proxies = globalConfig.getClass().getField("proxies").get(globalConfig);
                if (proxies != null) {
                    Object velocity = proxies.getClass().getField("velocity").get(proxies);
                    if (velocity != null && Boolean.TRUE.equals(velocity.getClass().getField("enabled").get(velocity))) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // Legacy Paper 1.13-1.18 Velocity forwarding
        try {
            Object velocitySupport = Class.forName("com.destroystokyo.paper.PaperConfig")
                    .getField("velocitySupport").get(null);
            if (Boolean.TRUE.equals(velocitySupport)) {
                return true;
            }
        } catch (Throwable ignored) {
        }

        return false;
    }

    public BungeeManager() {
        this.secretOverride = null;
        this.actionHandler = DEFAULT_HANDLER;

        this.isBungee = detectProxyMode() && BungeeAPI.bungee;
        if (!this.isBungee) {
            return;
        }

        Bukkit.getMessenger().registerOutgoingPluginChannel(Atlas.getInstance(), channelOut);
        Bukkit.getMessenger().registerOutgoingPluginChannel(Atlas.getInstance(), atlasOut);
        Bukkit.getMessenger().registerIncomingPluginChannel(Atlas.getInstance(), channelIn, this);
        Bukkit.getMessenger().registerIncomingPluginChannel(Atlas.getInstance(), atlasIn, this);

        if (!isAuthenticated()) {
            Bukkit.getLogger().log(Level.WARNING,
                    "BungeeCord mode is enabled, but 'bungeeSecret' is not configured (must be at least "
                            + BungeeProtocol.MIN_SECRET_LENGTH + " characters) in plugins/Atlas/config.yml. "
                            + "Set it to match the secret in AtlasBungee/AtlasVelocity. "
                            + "Incoming atlas:in and BungeeCord Forward messages will be rejected until configured.");
        } else {
            sendHeartbeat(true);
        }

        // If no players are online, we'll have to wait to send things
        serverCheckTask = RunUtils.taskTimer(() -> {
            if (Bukkit.getOnlinePlayers().isEmpty()) {
                awaitingHeartbeatSince = 0L;
                return;
            }

            flushPending();

            if (isAuthenticated()) {
                long now = System.currentTimeMillis();
                if (receivedHeartbeat) {
                    receivedHeartbeat = false;
                    warnedMissingAtlasBungee = false;
                    awaitingHeartbeatSince = 0L;
                    sendHeartbeat(false);
                } else if (awaitingHeartbeatSince == 0L) {
                    sendHeartbeat(false);
                } else if (now - awaitingHeartbeatSince > 8000L) {
                    // Only expire after waiting >8s while players remained continuously online.
                    if (atlasBungeeInstalled) {
                        atlasBungeeInstalled = false;
                        if (!warnedMissingAtlasBungee) {
                            warnedMissingAtlasBungee = true;
                            Bukkit.getLogger().log(Level.WARNING, "If you are running a BungeeCord server, it is"
                                    + " recommended you also install AtlasBungee for certain features to work. Download it"
                                    + " from: https://github.com/funkemunky/Atlas/releases");
                        }
                    }
                    if (now - lastHeartbeatSent > 8000L) {
                        sendHeartbeat(false);
                    }
                }
            }
        }, 60, 40);
    }

    BungeeManager(boolean isBungee, String secret, IncomingActionHandler actionHandler) {
        this.isBungee = isBungee;
        this.secretOverride = secret != null ? secret : "";
        this.actionHandler = actionHandler != null ? actionHandler : DEFAULT_HANDLER;
    }

    private String getSecret() {
        return secretOverride != null ? secretOverride : BungeeAPI.bungeeSecret;
    }

    public boolean isAuthenticated() {
        return isBungee && BungeeProtocol.isValidSecret(getSecret());
    }

    public boolean isAtlasProxyReady() {
        return isAuthenticated() && atlasBungeeInstalled;
    }

    public void shutdown() {
        if (serverCheckTask != null) {
            serverCheckTask.cancel();
            serverCheckTask = null;
        }
        toSend.clear();
        versionsMap.clear();
        bungeeServers.clear();
        atlasBungeeInstalled = false;
        receivedHeartbeat = false;
        awaitingHeartbeatSince = 0L;
        expectingServersResponse = false;

        if (isBungee && Atlas.getInstance() != null && Bukkit.getServer() != null) {
            Bukkit.getMessenger().unregisterIncomingPluginChannel(Atlas.getInstance(), channelIn, this);
            Bukkit.getMessenger().unregisterIncomingPluginChannel(Atlas.getInstance(), atlasIn, this);
            Bukkit.getMessenger().unregisterOutgoingPluginChannel(Atlas.getInstance(), channelOut);
            Bukkit.getMessenger().unregisterOutgoingPluginChannel(Atlas.getInstance(), atlasOut);
        }
    }

    private boolean isListening(Player player, String channel) {
        if (player == null || channel == null || !player.isOnline()) {
            return false;
        }
        java.util.Set<String> channels = player.getListeningPluginChannels();
        if (channels == null) {
            return false;
        }
        if (channels.contains(channel)) {
            return true;
        }
        if (channel.equals(channelOut)) {
            return channels.contains(BUNGEE_MAIN_CHANNEL);
        }
        if (channel.equals(BUNGEE_MAIN_CHANNEL)) {
            return channels.contains(channelOut);
        }
        return false;
    }

    private boolean sendOverListeningPlayer(byte[] data, String out) {
        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
            if (isListening(onlinePlayer, out)) {
                onlinePlayer.sendPluginMessage(Atlas.getInstance(), out, data);
                return true;
            }
        }
        return false;
    }

    private void flushPending() {
        int pending = toSend.size();
        for (int i = 0; i < pending; i++) {
            Tuple<String, byte[]> next = toSend.poll();
            if (next == null) {
                break;
            }
            if (!sendOverListeningPlayer(next.two, next.one) && toSend.size() < MAX_PENDING_MESSAGES) {
                toSend.offer(next);
            }
        }
    }

    public void onPlayerRegisterChannel(Player player, String channel) {
        if (!isBungee || player == null || channel == null) {
            return;
        }
        if (channel.equals(atlasOut)) {
            flushPending();
            if (isAuthenticated()) {
                if (!atlasBungeeInstalled && awaitingHeartbeatSince == 0L) {
                    sendHeartbeat(false);
                }
                if (isAtlasProxyReady() && !versionsMap.containsKey(player.getUniqueId())) {
                    try {
                        byte[] payload = BungeeProtocol.encodeUuidRequest("version", player.getUniqueId());
                        sendSignedAtlasOut(player, payload);
                    } catch (IOException | IllegalArgumentException ignored) {
                    }
                }
            }
        } else if (channel.equals(channelOut) || channel.equals(BUNGEE_MAIN_CHANNEL)) {
            flushPending();
        }
    }

    public void requestServers() {
        if (!isBungee) {
            return;
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(baos);
            out.writeUTF("GetServers");
            out.flush();
            expectingServersResponse = true;
            sendData(baos.toByteArray(), channelOut);
        } catch (IOException e) {
            if (Atlas.debugMode) {
                e.printStackTrace();
            }
        }
    }

    void markExpectingServersResponse() {
        this.expectingServersResponse = true;
    }

    private void sendHeartbeat(boolean reloadChannels) {
        if (!isAuthenticated()) {
            return;
        }
        try {
            byte[] signed = BungeeProtocol.sign(getSecret(), BungeeProtocol.DOMAIN_ATLAS_OUT,
                    BungeeProtocol.encodeHeartbeat(reloadChannels));
            if (sendOverListeningPlayer(signed, atlasOut)) {
                long now = System.currentTimeMillis();
                lastHeartbeatSent = now;
                if (awaitingHeartbeatSince == 0L) {
                    awaitingHeartbeatSince = now;
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            if (Atlas.debugMode) {
                e.printStackTrace();
            }
        }
    }

    public void sendSignedAtlasOut(byte[] payload) {
        sendSignedAtlasOut(null, payload);
    }

    public void sendSignedAtlasOut(Player player, byte[] payload) {
        if (!isAuthenticated() || payload == null) return;

        byte[] signed = BungeeProtocol.sign(getSecret(), BungeeProtocol.DOMAIN_ATLAS_OUT, payload);
        if (isListening(player, atlasOut)) {
            player.sendPluginMessage(Atlas.getInstance(), atlasOut, signed);
        } else {
            sendData(signed, atlasOut);
        }
    }

    public void sendData(byte[] data, String out) {
        if (!isBungee || data == null || out == null) return;

        if (!sendOverListeningPlayer(data, out) && toSend.size() < MAX_PENDING_MESSAGES) {
            toSend.offer(new Tuple<>(out, data));
        }
    }

    public void sendData(byte[] data) {
        sendData(data, channelOut);
    }

    public void sendObjects(String server, Object... objects) throws IOException {
        if (!isAuthenticated() || server == null) return;

        byte[] encodedObjects = BungeeProtocol.encodeObjects(objects);
        boolean override = server.toLowerCase(Locale.ROOT).contains("override") && server.contains("_");
        if (override) {
            if (!isAtlasProxyReady()) {
                return;
            }
            sendSignedAtlasOut(BungeeProtocol.encodeSendObjectsEnvelope(server, encodedObjects));
            return;
        }

        byte[] signed = BungeeProtocol.sign(getSecret(), BungeeProtocol.DOMAIN_BUNGEE_FORWARD, encodedObjects);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        DataOutputStream stream = new DataOutputStream(output);
        stream.writeUTF("Forward");
        stream.writeUTF(server);
        stream.writeUTF("Forward");
        stream.writeShort(signed.length);
        stream.write(signed);
        stream.flush();

        byte[] frame = output.toByteArray();
        if (frame.length > BungeeProtocol.MAX_ENVELOPE_BYTES) {
            throw new IllegalArgumentException("BungeeCord Forward payload exceeds maximum length: " + frame.length);
        }
        sendData(frame, channelOut);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] bytes) {
        handleIncomingMessage(channel, bytes);
    }

    boolean handleIncomingMessage(String channel, byte[] bytes) {
        if (!isBungee || channel == null || bytes == null || bytes.length == 0) {
            return false;
        }

        try {
            if (channel.equals(channelIn) || channel.equals(BUNGEE_MAIN_CHANNEL)) {
                ByteArrayInputStream bais = new ByteArrayInputStream(bytes);
                DataInputStream input = new DataInputStream(bais);
                String type = input.readUTF();

                switch (type) {
                    case "Forward": {
                        short rawLen = input.readShort();
                        if (rawLen <= 0 || rawLen > BungeeProtocol.MAX_ENVELOPE_BYTES || rawLen > bais.available()) {
                            return false;
                        }

                        byte[] envelope = new byte[rawLen];
                        input.readFully(envelope);

                        byte[] verified = BungeeProtocol.verifyAndUnwrap(
                                getSecret(), BungeeProtocol.DOMAIN_BUNGEE_FORWARD, envelope);
                        if (verified == null) {
                            return false;
                        }

                        Object[] objects = BungeeProtocol.decodeObjects(verified);
                        actionHandler.onReceiveObjects(objects, type);
                        return true;
                    }
                    case "GetServers": {
                        if (!expectingServersResponse) {
                            return false;
                        }
                        expectingServersResponse = false;
                        String raw = input.readUTF();
                        if (raw.length() > BungeeProtocol.MAX_GET_SERVERS_LEN) {
                            return false;
                        }

                        List<String> servers;
                        if (raw.isEmpty()) {
                            servers = Collections.emptyList();
                        } else {
                            String[] split = raw.split(", ");
                            int limit = Math.min(split.length, BungeeProtocol.MAX_SERVERS);
                            servers = new ArrayList<>(limit);
                            for (int i = 0; i < limit; i++) {
                                servers.add(split[i]);
                            }
                        }

                        if (Atlas.debugMode && Atlas.getInstance() != null) {
                            Atlas.getInstance().alog(true, "&7Grabbed servers.");
                        }
                        synchronized (bungeeServers) {
                            bungeeServers.clear();
                            bungeeServers.addAll(servers);
                        }
                        return true;
                    }
                    default:
                        return false;
                }
            } else if (channel.equals(atlasIn)) {
                byte[] verified = BungeeProtocol.verifyAndUnwrap(
                        getSecret(), BungeeProtocol.DOMAIN_ATLAS_IN, bytes);
                if (verified == null) {
                    return false;
                }

                ByteArrayInputStream bais = new ByteArrayInputStream(verified);
                DataInputStream input = new DataInputStream(bais);
                String dataType = input.readUTF();

                switch (dataType) {
                    case "heartbeat": {
                        atlasBungeeInstalled = true;
                        warnedMissingAtlasBungee = false;
                        awaitingHeartbeatSince = 0L;
                        lastHeartbeatReceive = System.currentTimeMillis();
                        receivedHeartbeat = true;
                        return true;
                    }
                    case "mods": {
                        UUID uuid = new UUID(input.readLong(), input.readLong());
                        boolean hasMods = input.readBoolean();
                        if (hasMods) {
                            int count = input.readInt();
                            if (count < 0 || count > BungeeProtocol.MAX_MODS || count * 2 > bais.available()) {
                                return false;
                            }
                            Map<String, String> mods = new HashMap<>(count);
                            for (int i = 0; i < count; i++) {
                                String modId = input.readUTF();
                                String version = input.readUTF();
                                mods.put(modId, version);
                            }
                            actionHandler.onReceiveMods(uuid, mods);
                        }
                        return true;
                    }
                    case "sendObjects": {
                        String type = input.readUTF();
                        int len = input.readInt();
                        if (len < 0 || len > BungeeProtocol.MAX_BODY_BYTES || len > bais.available()) {
                            return false;
                        }

                        byte[] objectBytes = new byte[len];
                        input.readFully(objectBytes);

                        Object[] objects = BungeeProtocol.decodeObjects(objectBytes);
                        actionHandler.onReceiveObjects(objects, type);
                        return true;
                    }
                    case "version": {
                        boolean success = input.readBoolean();
                        int version = input.readInt();
                        UUID uuid = new UUID(input.readLong(), input.readLong());
                        String brand = input.readUTF();
                        boolean legacy = input.readBoolean();

                        if (success) {
                            versionsMap.put(uuid, new Version(version, brand, legacy));
                        }
                        return true;
                    }
                    default:
                        return false;
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            if (Atlas.debugMode) {
                e.printStackTrace();
            }
        }
        return false;
    }
}
