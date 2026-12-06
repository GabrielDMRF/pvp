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

public final class DuelListener implements Listener {
    private final DuelService duelService;

    public DuelListener(DuelService duelService) {
        this.duelService = duelService;
    }

    @EventHandler(ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player defeated = event.getEntity();
        if (!duelService.isInMatch(defeated.getUniqueId())) {
            return;
        }
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setDroppedExp(0);
        duelService.handleDeath(defeated);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMatchEndingDamage(EntityDamageByEntityEvent event) {
        Player attacker = damagePlayer(event);
        Player victim = event.getEntity() instanceof Player player ? player : null;
        if (attacker != null && duelService.isInMatch(attacker.getUniqueId())
                && (victim == null || !duelService.canDamage(attacker.getUniqueId(), victim.getUniqueId()))) {
            event.setCancelled(true);
            return;
        }
        if (victim != null && duelService.isInMatch(victim.getUniqueId())
                && (attacker == null || !duelService.canDamage(attacker.getUniqueId(), victim.getUniqueId()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEndingDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player victim && duelService.isEnding(victim.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        duelService.handleQuit(event.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        duelService.handleRespawn(event.getPlayer());
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() != null && !duelService.isMovementAllowed(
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
