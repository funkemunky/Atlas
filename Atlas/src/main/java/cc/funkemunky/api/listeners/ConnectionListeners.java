package cc.funkemunky.api.listeners;

import cc.funkemunky.api.Atlas;
import cc.funkemunky.api.bungee.BungeeManager;
import cc.funkemunky.api.bungee.BungeeProtocol;
import cc.funkemunky.api.tinyprotocol.api.TinyProtocolHandler;
import cc.funkemunky.api.utils.Init;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.IOException;

@Init
public class ConnectionListeners implements Listener {

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        TinyProtocolHandler.bungeeVersionCache.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        BungeeManager bungeeManager = Atlas.getInstance().getBungeeManager();
        if (bungeeManager != null && bungeeManager.isAuthenticated()) {
            try {
                byte[] payload = BungeeProtocol.encodeUuidRequest("version", event.getPlayer().getUniqueId());
                bungeeManager.sendSignedAtlasOut(event.getPlayer(), payload);
            } catch (IOException | IllegalArgumentException e) {
                e.printStackTrace();
            }
        }
    }
}
