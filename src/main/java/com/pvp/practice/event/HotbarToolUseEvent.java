package com.pvp.practice.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerInteractEvent;

public final class HotbarToolUseEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final String toolId;
    private final PlayerInteractEvent interaction;

    public HotbarToolUseEvent(Player player, String toolId, PlayerInteractEvent interaction) {
        this.player = player;
        this.toolId = toolId;
        this.interaction = interaction;
    }

    public Player getPlayer() {
        return player;
    }

    public String getToolId() {
        return toolId;
    }

    public PlayerInteractEvent getInteraction() {
        return interaction;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
