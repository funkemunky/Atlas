package cc.funkemunky.api.bungee;

import cc.funkemunky.api.Atlas;
import cc.funkemunky.api.bungee.objects.BungeePlayer;
import cc.funkemunky.api.bungee.objects.Version;
import cc.funkemunky.api.utils.Color;
import cc.funkemunky.api.utils.ConfigSetting;
import cc.funkemunky.api.utils.Init;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.UUID;
import java.util.logging.Level;


@Init
public class BungeeAPI {

    @ConfigSetting(name = "bungee")
    public static boolean bungee = true;

    @ConfigSetting(name = "bungeeSecret", hide = true)
    public static volatile String bungeeSecret = "";

    public static void broadcastMessage(String message) {
        broadcastMessage(message, "");
    }

    public static void broadcastMessage(String message, String permission) {
        BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
        if (bungeeManager == null || !bungeeManager.isAtlasProxyReady()) return;

        try {
            byte[] payload = BungeeProtocol.encodeBroadcast(message, permission);
            bungeeManager.sendSignedAtlasOut(payload);
        } catch (IOException | IllegalArgumentException e) {
            Atlas.getInstance().getLogger().log(Level.WARNING, "Failed to send broadcast msg", e);
        }
    }

    public static void movePlayerToServer(String playerName, String server) {
        BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
        if (bungeeManager == null || !bungeeManager.isBungee() || playerName == null || server == null) return;

        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        DataOutputStream oStream = new DataOutputStream(stream);

        try {
            oStream.writeUTF("ConnectOther");
            oStream.writeUTF(playerName);
            oStream.writeUTF(server);
            oStream.flush();
        } catch (IOException e) {
            Atlas.getInstance().getLogger().log(Level.WARNING, "Failed to move player to server", e);
            return;
        }
        bungeeManager.sendData(stream.toByteArray());
    }

    public static void movePlayerToServer(UUID uuid, String server) {
        movePlayerToServer(Bukkit.getOfflinePlayer(uuid).getName(), server);
    }

    public static void kickPlayer(String name, String reason) {
        BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
        if (bungeeManager == null || !bungeeManager.isBungee() || name == null || reason == null) return;

        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        DataOutputStream oStream = new DataOutputStream(stream);

        try {
            oStream.writeUTF("KickPlayer");
            oStream.writeUTF(name);
            oStream.writeUTF(reason);
            oStream.flush();
        } catch (IOException e) {
            Atlas.getInstance().getLogger().log(Level.WARNING, "Failed to kick player", e);
            return;
        }

        bungeeManager.sendData(stream.toByteArray());
    }

    public static void requestVersionFromBungee(UUID uuid) {
        BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
        if (uuid == null || bungeeManager == null || !bungeeManager.isAuthenticated()) return;

        try {
            byte[] payload = BungeeProtocol.encodeUuidRequest("version", uuid);
            bungeeManager.sendSignedAtlasOut(payload);
        } catch (IOException | IllegalArgumentException e) {
            Atlas.getInstance().getLogger().log(Level.WARNING, "Failed to request version from Bungee", e);
        }
    }

    public static void sendMessageToPlayer(String name, String message) {
        BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
        if (bungeeManager == null || !bungeeManager.isBungee() || name == null || message == null) return;

        try {
            ByteArrayOutputStream stream = new ByteArrayOutputStream();
            DataOutputStream oStream = new DataOutputStream(stream);
            oStream.writeUTF("Message");
            oStream.writeUTF(name);
            oStream.writeUTF(Color.translate(message));
            oStream.flush();
            bungeeManager.sendData(stream.toByteArray());
        } catch (IOException e) {
            Atlas.getInstance().getLogger().log(Level.WARNING, "Failed to send message to player: " + name, e);
        }
    }

    public static void sendMessageToPlayer(BungeePlayer player, String message) {
        sendMessageToPlayer(player.name, message);
    }

    @Deprecated
    public static int getPlayerVersion(Player player) {
        if (player == null || Atlas.getInstance() == null || Atlas.getInstance().getBungeeManager() == null) return -1;

        Version version = Atlas.getInstance().getBungeeManager().getVersionsMap().get(player.getUniqueId());
        if (version != null) {
            return version.version;
        }

        return -1;
    }

    public static Version getVersion(UUID uuid) {
        if (uuid == null || Atlas.getInstance() == null || Atlas.getInstance().getBungeeManager() == null) return null;

        return Atlas.getInstance().getBungeeManager().getVersionsMap().computeIfAbsent(uuid, key -> {
            requestVersionFromBungee(uuid);
            return null;
        });
    }

    public static void sendCommand(String command) {
        BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
        if (command == null || bungeeManager == null || !bungeeManager.isAtlasProxyReady()) return;

        try {
            byte[] payload = BungeeProtocol.encodeCommand(command);
            bungeeManager.sendSignedAtlasOut(payload);
        } catch (IOException | IllegalArgumentException e) {
            Atlas.getInstance().getLogger().log(Level.WARNING, "Failed to send command to Bungee", e);
        }
    }

    public static void kickPlayer(UUID uuid, String reason) {
        kickPlayer(Bukkit.getOfflinePlayer(uuid).getName(), reason);
    }
}
