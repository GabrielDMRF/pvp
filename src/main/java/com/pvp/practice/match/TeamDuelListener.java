package com.pvp.practice.match;

import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

public final class TeamDuelListener implements Listener {
    private final TeamDuelService teamDuelService;

    public TeamDuelListener(TeamDuelService teamDuelService) {
        this.teamDuelService = teamDuelService;
    }

    @EventHandler(ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (!teamDuelService.isInMatch(player.getUniqueId())) {
            return;
        }
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setDroppedExp(0);
        teamDuelService.handleDeath(player);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlayerDamage(EntityDamageByEntityEvent event) {
        Player attacker = damagePlayer(event);
        Player victim = event.getEntity() instanceof Player player ? player : null;
        if (attacker != null && teamDuelService.isInMatch(attacker.getUniqueId())
                && (victim == null
                || !teamDuelService.canDamage(attacker.getUniqueId(), victim.getUniqueId()))) {
            event.setCancelled(true);
            return;
        }
        if (victim != null && teamDuelService.isInMatch(victim.getUniqueId())
                && (attacker == null
                || !teamDuelService.canDamage(attacker.getUniqueId(), victim.getUniqueId()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEndingDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player
                && teamDuelService.isEnding(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        teamDuelService.handleQuit(event.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        teamDuelService.handleRespawn(event.getPlayer(), event);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() != null && !teamDuelService.isMovementAllowed(
                event.getPlayer().getUniqueId(), event.getTo())) {
            event.setCancelled(true);
        }
    }

    private Player damagePlayer(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player) {
            return player;
        }
        if (event.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof Player player) {
            return player;
        }
        return null;
    }
}
