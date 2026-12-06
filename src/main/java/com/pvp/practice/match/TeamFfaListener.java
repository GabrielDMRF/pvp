package com.pvp.practice.match;

import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

public final class TeamFfaListener implements Listener {
    private final TeamFfaService teamFfaService;

    public TeamFfaListener(TeamFfaService teamFfaService) {
        this.teamFfaService = teamFfaService;
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        Player attacker = damagePlayer(event);
        Player victim = event.getEntity() instanceof Player player ? player : null;
        if (attacker != null && teamFfaService.isInTeamFfa(attacker.getUniqueId())
                && (victim == null
                || !teamFfaService.canDamage(attacker.getUniqueId(), victim.getUniqueId()))) {
            event.setCancelled(true);
            return;
        }
        if (victim != null && teamFfaService.isInTeamFfa(victim.getUniqueId())
                && (attacker == null
                || !teamFfaService.canDamage(attacker.getUniqueId(), victim.getUniqueId()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (!teamFfaService.isActiveParticipant(player.getUniqueId())) {
            return;
        }
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setDroppedExp(0);
        teamFfaService.handleDeath(player);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        teamFfaService.handleRespawn(event.getPlayer(), event);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() != null && !teamFfaService.isMovementAllowed(
                event.getPlayer().getUniqueId(), event.getTo())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        teamFfaService.handleQuit(event.getPlayer());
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
