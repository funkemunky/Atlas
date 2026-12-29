package cc.funkemunky.api.listeners;

import cc.funkemunky.api.Atlas;
import cc.funkemunky.api.bungee.BungeeManager;
import cc.funkemunky.api.bungee.BungeeProtocol;
import cc.funkemunky.api.tinyprotocol.api.TinyProtocolHandler;
import cc.funkemunky.api.utils.Init;
import cc.funkemunky.api.utils.RunUtils;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;

import java.io.IOException;
import java.util.UUID;

@Init
public class ConnectionListeners implements Listener {

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        TinyProtocolHandler.bungeeVersionCache.remove(uuid);
        BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
        if (bungeeManager != null) {
            bungeeManager.getVersionsMap().remove(uuid);
        }
    }

    @EventHandler
    public void onChannelRegister(PlayerRegisterChannelEvent event) {
        BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
        if (bungeeManager != null) {
            bungeeManager.onPlayerRegisterChannel(event.getPlayer(), event.getChannel());
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        RunUtils.taskLater(() -> {
            if (!player.isOnline()) {
                return;
            }
            BungeeManager bungeeManager = Atlas.getInstance() != null ? Atlas.getInstance().getBungeeManager() : null;
            if (bungeeManager != null && bungeeManager.isAtlasProxyReady()
                    && !bungeeManager.getVersionsMap().containsKey(player.getUniqueId())) {
                try {
                    byte[] payload = BungeeProtocol.encodeUuidRequest("version", player.getUniqueId());
                    bungeeManager.sendSignedAtlasOut(player, payload);
                } catch (IOException | IllegalArgumentException e) {
                    e.printStackTrace();
                }
            }
        }, 20L);
    }
}
