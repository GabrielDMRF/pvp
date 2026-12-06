package com.pvp.practice.command;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.service.SpawnService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class SpawnCommand implements CommandExecutor {
    private final PracticeTournamentPlugin plugin;
    private final SpawnService spawnService;

    public SpawnCommand(PracticeTournamentPlugin plugin, SpawnService spawnService) {
        this.plugin = plugin;
        this.spawnService = spawnService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.message("players-only"));
            return true;
        }
        if (args.length != 0) {
            return false;
        }
        if (plugin.getFfaService() != null
                && plugin.getFfaService().isInFfa(player.getUniqueId())) {
            player.sendMessage(plugin.message("ffa-leave-first"));
            return true;
        }
        if (plugin.getTeamFfaService() != null
                && plugin.getTeamFfaService().isInTeamFfa(player.getUniqueId())) {
            player.sendMessage(plugin.message("ffa-leave-first"));
            return true;
        }
        spawnService.teleport(player, true, true);
        return true;
    }
}
