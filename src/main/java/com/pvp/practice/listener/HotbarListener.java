package com.pvp.practice.listener;

import com.pvp.practice.service.HotbarService;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;

public final class HotbarListener implements Listener {
    private final HotbarService hotbarService;

    public HotbarListener(HotbarService hotbarService) {
        this.hotbarService = hotbarService;
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        hotbarService.handleInteraction(event);
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent event) {
        if (hotbarService.isHotbarTool(event.getItemDrop().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        int hotbarButton = event.getHotbarButton();
        boolean swapsWithTool = hotbarButton >= 0
                && event.getWhoClicked() instanceof Player player
                && hotbarService.isHotbarTool(player.getInventory().getItem(hotbarButton));
        if (swapsWithTool
                || hotbarService.isHotbarTool(event.getCurrentItem())
                || hotbarService.isHotbarTool(event.getCursor())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        boolean movingTool = hotbarService.isHotbarTool(event.getOldCursor());
        if (!movingTool) {
            for (Integer rawSlot : event.getNewItems().keySet()) {
                if (rawSlot != null && hotbarService.isHotbarTool(event.getView().getItem(rawSlot))) {
                    movingTool = true;
                    break;
                }
            }
        }
        if (movingTool) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (hotbarService.isHotbarTool(event.getMainHandItem())
                || hotbarService.isHotbarTool(event.getOffHandItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPickup(EntityPickupItemEvent event) {
        if (hotbarService.isHotbarTool(event.getItem().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDeath(EntityDeathEvent event) {
        if (event.getEntity() instanceof Player) {
            event.getDrops().removeIf(hotbarService::isHotbarTool);
        }
    }
}
