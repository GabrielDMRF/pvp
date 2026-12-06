package com.pvp.practice.party;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

public final class PartyListener implements Listener {
    private final PartyService partyService;

    public PartyListener(PartyService partyService) {
        this.partyService = partyService;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        partyService.handleQuit(event.getPlayer());
    }

    @EventHandler
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent event) {
        partyService.loadPlayerPreferences(event.getPlayer());
    }
}
