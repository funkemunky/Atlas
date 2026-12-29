package cc.funkemunky.bungee.data.user;

import cc.funkemunky.bungee.data.ModData;
import net.md_5.bungee.BungeeCord;
import net.md_5.bungee.api.connection.ProxiedPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class User {

    private static final Map<UUID, User> users = new ConcurrentHashMap<>();

    public volatile ModData modData;
    public final UUID uuid;
    public volatile int version;
    public volatile String brand;
    public volatile boolean legacy;

    public User(UUID uuid) {
        this.uuid = uuid;
    }

    public ProxiedPlayer getPlayer() {
        return BungeeCord.getInstance().getPlayer(uuid);
    }

    public static User getUser(UUID uuid) {
        return users.computeIfAbsent(uuid, User::new);
    }

    public static User getExistingUser(UUID uuid) {
        return uuid != null ? users.get(uuid) : null;
    }

    public static void removeUser(UUID uuid) {
        if (uuid != null) {
            users.remove(uuid);
        }
    }
}
