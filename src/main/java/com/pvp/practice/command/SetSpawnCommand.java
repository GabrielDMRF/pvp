package com.pvp.practice.command;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.service.SpawnService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.logging.Level;

public final class SetSpawnCommand implements CommandExecutor {
    private final PracticeTournamentPlugin plugin;
    private final SpawnService spawnService;

    public SetSpawnCommand(PracticeTournamentPlugin plugin, SpawnService spawnService) {
        this.plugin = plugin;
        this.spawnService = spawnService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.message("players-only"));
            return true;
        }
        if (!player.hasPermission("practice.admin.setspawn")) {
            player.sendMessage(plugin.message("no-permission"));
            return true;
        }
        if (args.length != 0) {
            return false;
        }

        try {
            spawnService.setSpawn(player.getLocation());
            player.sendMessage(plugin.message("spawn-set"));
        } catch (IOException | IllegalArgumentException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not save spawn set by " + player.getUniqueId()
                    + " (" + player.getName() + ")", exception);
            player.sendMessage(plugin.message("spawn-save-failed"));
        }
        return true;
    }
}
