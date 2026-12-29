package cc.funkemunky.api.handlers;

import cc.funkemunky.api.Atlas;
import cc.funkemunky.api.bungee.BungeeManager;
import cc.funkemunky.api.bungee.BungeeProtocol;
import cc.funkemunky.api.tinyprotocol.api.ProtocolVersion;
import cc.funkemunky.api.utils.ConfigSetting;
import cc.funkemunky.api.utils.Init;
import cc.funkemunky.api.utils.RunUtils;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Init
public class ForgeHandler implements Listener, PluginMessageListener {

    public ForgeHandler() {
        Atlas.getInstance().getServer().getMessenger()
                .registerIncomingPluginChannel(Atlas.getInstance(), ProtocolVersion.getGameVersion().isOrAbove(ProtocolVersion.V1_13)
                        ? "fml:handshake" : "FML|HS", this);
        Atlas.getInstance().getServer().getMessenger()
                .registerOutgoingPluginChannel(Atlas.getInstance(), ProtocolVersion.getGameVersion().isOrAbove(ProtocolVersion.V1_13)
                        ? "fml:handshake" : "FML|HS");
        INSTANCE = this;
    }

    @ConfigSetting(path = "forge", name = "enabled")
    private static volatile boolean enabled = false;

    @ConfigSetting(path = "forge", name = "bungee")
    public static volatile boolean fromBungee = false;

    private static final Map<UUID, ModData> mods = new ConcurrentHashMap<>();

    private static ForgeHandler INSTANCE;

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (enabled) {
            if (!Atlas.getInstance().getBungeeManager().isBungee()) {
                Player player = event.getPlayer();

                new BukkitRunnable() {
                    @Override
                    public void run() {
                        if (!player.isOnline()) {
                            return;
                        }
                        sendFmlPacket(player, (byte) -2);
                        sendFmlPacket(player, (byte) 0, (byte) 2, (byte) 0, (byte) 0, (byte) 0, (byte) 0);
                    }
                }.runTaskLater(Atlas.getInstance(), 20L);
            } else {
                Player player = event.getPlayer();
                RunUtils.taskLater(() -> queryBungeeMods(player), 80L);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            mods.remove(event.getPlayer().getUniqueId());
        }
    }

    public static void clearMods() {
        mods.clear();
    }

    /**
     * Sends a packet through the FML|HS channel
     *
     * @param player The player to send the packet to
     * @param data The data to send with the packet
     */
    private static void sendFmlPacket(Player player, byte... data) {
        if (player == null || !player.isOnline()) {
            return;
        }
        player.sendPluginMessage(Atlas.getInstance(), ProtocolVersion.getGameVersion().isOrAbove(ProtocolVersion.V1_13)
                ? "fml:handshake" : "FML|HS", data);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] data) {
        if (!enabled || player == null || data == null || data.length == 0) {
            return;
        }
        BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
        if (bungeeManager != null && bungeeManager.isBungee()) {
            return;
        }
        // ModList has ID 2; capture once per session to prevent post-handshake spoofing.
        if (data[0] == 2) {
            UUID uuid = player.getUniqueId();
            if (mods.containsKey(uuid)) {
                return;
            }
            ModData modData = parseModData(data);
            if (!modData.getMods().isEmpty()) {
                mods.putIfAbsent(uuid, modData);
            }
            sendFmlPacket(player, (byte) 2, (byte) 0, (byte) 0, (byte) 0, (byte) 0);
        }
    }

    private static int readVarInt(byte[] data, int[] pos) {
        int numRead = 0;
        int result = 0;
        int currentByte;
        do {
            if (pos[0] >= data.length || numRead >= 5) {
                return -1;
            }
            currentByte = data[pos[0]++] & 0xFF;
            int value = currentByte & 0x7F;
            result |= (value << (7 * numRead));
            numRead++;
        } while ((currentByte & 0x80) != 0);
        return result < 0 ? -1 : result;
    }

    /**
     * Fetches a {@link ModData} object from raw Forge FML|HS ModList bytes using bounded VarInt parsing.
     *
     * @param data The input data
     * @return A ModData object
     */
    public static ModData parseModData(byte[] data) {
        Map<String, String> parsed = new HashMap<>();
        if (data == null || data.length < 2 || data[0] != 2) {
            return new ModData(parsed);
        }

        int[] pos = new int[]{1};
        int modCount = readVarInt(data, pos);
        if (modCount <= 0) {
            return new ModData(parsed);
        }

        int limit = Math.min(modCount, BungeeProtocol.MAX_MODS);
        for (int i = 0; i < limit; i++) {
            int nameLen = readVarInt(data, pos);
            if (nameLen < 0 || nameLen > data.length - pos[0]) {
                break;
            }
            String modId = new String(data, pos[0], nameLen, StandardCharsets.UTF_8);
            pos[0] += nameLen;

            int verLen = readVarInt(data, pos);
            if (verLen < 0 || verLen > data.length - pos[0]) {
                break;
            }
            String version = new String(data, pos[0], verLen, StandardCharsets.UTF_8);
            pos[0] += verLen;

            parsed.put(modId, version);
        }

        return new ModData(parsed);
    }

    public static ModData getMods(Player player) {
        if (player == null) {
            return null;
        }
        return mods.computeIfAbsent(player.getUniqueId(), key -> {
            BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
            if (bungeeManager != null && bungeeManager.isBungee() && INSTANCE != null) {
                INSTANCE.queryBungeeMods(player);
            }
            return null;
        });
    }

    public static void runBungeeModChecker(Player player, Map<String, String> modStrings) {
        if (player == null || modStrings == null) {
            return;
        }
        mods.put(player.getUniqueId(), new ModData(modStrings));
    }

    private void queryBungeeMods(Player player) {
        BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
        if (player != null && player.isOnline() && bungeeManager != null && bungeeManager.isAtlasProxyReady()) {
            try {
                byte[] payload = BungeeProtocol.encodeUuidRequest("mods", player.getUniqueId());
                bungeeManager.sendSignedAtlasOut(player, payload);
            } catch (IOException | IllegalArgumentException e) {
                e.printStackTrace();
            }
        }
    }
}
