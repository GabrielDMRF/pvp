package com.pvp.practice.friend;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

public final class FriendListener implements Listener {
    private final FriendService friendService;

    public FriendListener(FriendService friendService) {
        this.friendService = friendService;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        friendService.handleQuit(event.getPlayer());
    }
}
