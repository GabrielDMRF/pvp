package com.pvp.practice.listener;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.match.DuelService;
import com.pvp.practice.match.TeamDuelService;
import com.pvp.practice.playerstate.PlayerStateManager;
import com.pvp.practice.service.HotbarService;
import com.pvp.practice.service.SpawnService;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

import java.util.logging.Level;

public final class PlayerLifecycleListener implements Listener {
    private final PracticeTournamentPlugin plugin;
    private final SpawnService spawnService;
    private final HotbarService hotbarService;
    private final PlayerStateManager playerStateManager;
    private final DuelService duelService;
    private final TeamDuelService teamDuelService;

    public PlayerLifecycleListener(
            PracticeTournamentPlugin plugin,
            SpawnService spawnService,
            HotbarService hotbarService,
            PlayerStateManager playerStateManager,
            DuelService duelService,
            TeamDuelService teamDuelService
    ) {
        this.plugin = plugin;
        this.spawnService = spawnService;
        this.hotbarService = hotbarService;
        this.playerStateManager = playerStateManager;
        this.duelService = duelService;
        this.teamDuelService = teamDuelService;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        playerStateManager.restoreIfPresent(player).whenComplete((restored, exception) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    if (exception != null) {
                        plugin.getLogger().log(Level.SEVERE,
                                "Could not recover session for joining player " + player.getUniqueId(), exception);
                        return;
                    }
                    duelService.handlePlayerStateRestored(player.getUniqueId());
                    if (Boolean.TRUE.equals(restored)) {
                        teamDuelService.handlePlayerStateRestored(player.getUniqueId());
                        if (plugin.getTeamFfaService() != null) {
                            plugin.getTeamFfaService().handlePlayerStateRestored(player.getUniqueId());
                        }
                    }
                    if (!Boolean.TRUE.equals(restored)) {
                        spawnService.teleport(player, false, false);
                    }
                    hotbarService.apply(player);
                });
            } catch (RuntimeException schedulerException) {
                plugin.getLogger().log(Level.SEVERE, "Could not schedule join recovery for player "
                        + player.getUniqueId(), schedulerException);
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        playerStateManager.markDisconnected(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        if (playerStateManager.isInSession(event.getPlayer().getUniqueId())) {
            return;
        }
        Location spawn = spawnService.getSpawn();
        if (spawn != null) {
            event.setRespawnLocation(spawn);
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!playerStateManager.isInSession(event.getPlayer().getUniqueId())) {
                hotbarService.apply(event.getPlayer());
            }
        });
    }
}
