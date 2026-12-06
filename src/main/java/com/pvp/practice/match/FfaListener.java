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

public final class FfaListener implements Listener {
    private final FfaService ffaService;

    public FfaListener(FfaService ffaService) {
        this.ffaService = ffaService;
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        Player attacker = damagePlayer(event);
        Player victim = event.getEntity() instanceof Player player ? player : null;
        if (attacker != null && ffaService.isInFfa(attacker.getUniqueId())
                && (victim == null || !ffaService.canDamage(attacker.getUniqueId(), victim.getUniqueId()))) {
            event.setCancelled(true);
            return;
        }
        if (victim != null && ffaService.isInFfa(victim.getUniqueId())
                && (attacker == null || !ffaService.canDamage(attacker.getUniqueId(), victim.getUniqueId()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (!ffaService.isActiveParticipant(player.getUniqueId())) {
            return;
        }
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setDroppedExp(0);
        ffaService.handleDeath(player);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        ffaService.handleRespawn(event.getPlayer(), event);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() != null && !ffaService.isMovementAllowed(
                event.getPlayer().getUniqueId(), event.getTo())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        ffaService.handleQuit(event.getPlayer());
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
