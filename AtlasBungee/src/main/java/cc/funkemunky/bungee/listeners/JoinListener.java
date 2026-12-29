package cc.funkemunky.bungee.listeners;

import cc.funkemunky.bungee.AtlasBungee;
import cc.funkemunky.bungee.data.ModData;
import cc.funkemunky.bungee.data.user.User;
import cc.funkemunky.bungee.utils.AtlasBungeeProtocol;
import cc.funkemunky.bungee.utils.asm.Init;
import net.md_5.bungee.BungeeCord;
import net.md_5.bungee.UserConnection;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.event.PlayerDisconnectEvent;
import net.md_5.bungee.api.event.PluginMessageEvent;
import net.md_5.bungee.api.event.PostLoginEvent;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.event.EventHandler;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Init
public class JoinListener implements Listener {

    public static boolean isForgeSupport = false;
    public JoinListener() {
        if(BungeeCord.getInstance().getChannels().contains("FML|HS")) {
            BungeeCord.getInstance().unregisterChannel("FML|HS");
        }


        try {
            BungeeCord.getInstance().getConfig().getClass().getMethod("isForgeSupport");

            isForgeSupport = BungeeCord.getInstance().getConfig().isForgeSupport();
        } catch (NoSuchMethodException e) {
            isForgeSupport = false;
        }

    }

    @EventHandler
    public void onJoin(PostLoginEvent event) {
        ProxiedPlayer player = event.getPlayer();

        BungeeCord.getInstance().getScheduler().schedule(AtlasBungee.INSTANCE, () -> {
            User user = User.getUser(event.getPlayer().getUniqueId());
            if(!isForgeSupport) {
                if(user.brand != null && (user.brand.toLowerCase().contains("fml") || user.brand.toLowerCase().contains("forge"))) {
                    sendFmlPacket(user, (byte) -2, (byte) 0);
                    sendFmlPacket(user, (byte) 0, (byte) 2, (byte) 0, (byte) 0, (byte) 0, (byte) 0);
                    sendFmlPacket(user, (byte) 2, (byte) 0, (byte) 0, (byte) 0, (byte) 0);
                }
            } else if(event.getPlayer().isForgeUser()) {
                if(user != null) {
                    user.modData = new ModData(event.getPlayer().getModList());
                }
            }
        }, 1, TimeUnit.SECONDS);

        User user = User.getUser(event.getPlayer().getUniqueId());

        int version = -1;
        try {
            Class<?> Via = Class.forName("us.myles.ViaVersion.api.Via");
            Class<?> clazzViaAPI = Class.forName("us.myles.ViaVersion.api.ViaAPI");
            Object ViaAPI = Via.getMethod("getAPI").invoke(null);
            Method getPlayerVersion = clazzViaAPI.getMethod("getPlayerVersion", Object.class);
            version = (int) getPlayerVersion.invoke(ViaAPI, player);
        } catch(Exception e) {
            version = player.getPendingConnection().getVersion();
        }
        user.version = version;
    }

    @EventHandler
    public void onDisconnect(PlayerDisconnectEvent event) {
        User.removeUser(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onPME(PluginMessageEvent event) {
        if (isForgeSupport) {
            return;
        }
        if (!(event.getSender() instanceof UserConnection)) {
            return;
        }
        String tag = event.getTag();
        if (tag == null || (!tag.equals("FML|HS") && !tag.equals("fml:handshake"))) {
            return;
        }
        byte[] data = event.getData();
        // ModList has ID 2
        if (data != null && data.length > 0 && data[0] == 2) {
            UserConnection connection = (UserConnection) event.getSender();
            User user = User.getUser(connection.getUniqueId());
            if (user.modData != null) {
                return;
            }
            user.modData = parseModData(data);
        }
    }

    /**
     * Sends a packet through the FML|HS channel
     *
     * @param user The player to send the packet to
     * @param data The data to send with the packet
     */
    private static void sendFmlPacket(User user, byte... data) {
        ProxiedPlayer player = user != null ? user.getPlayer() : null;
        if (player == null) {
            return;
        }
        player.sendData(user.legacy ? "FML|HS" : "fml:handshake", data);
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

    static ModData parseModData(byte[] data) {
        Map<String, String> mods = new HashMap<>();
        if (data == null || data.length < 2 || data[0] != 2) {
            return new ModData(mods);
        }

        int[] pos = new int[]{1};
        int modCount = readVarInt(data, pos);
        if (modCount <= 0) {
            return new ModData(mods);
        }

        int limit = Math.min(modCount, AtlasBungeeProtocol.MAX_MODS);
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

            mods.put(modId, version);
        }

        return new ModData(mods);
    }
}
