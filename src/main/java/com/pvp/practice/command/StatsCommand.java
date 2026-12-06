package com.pvp.practice.command;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.database.DatabaseService;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.logging.Level;

public final class StatsCommand implements CommandExecutor, TabCompleter {
    private final PracticeTournamentPlugin plugin;

    public StatsCommand(PracticeTournamentPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player viewer)) {
            sender.sendMessage(plugin.message("players-only"));
            return true;
        }
        if (args.length > 1) {
            viewer.sendMessage(plugin.message("stats-help"));
            return true;
        }
        Player target = args.length == 0 ? viewer : Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            viewer.sendMessage(plugin.message("stats-player-unavailable"));
            return true;
        }

        plugin.getDatabaseService().loadPlayerStatistics(target.getUniqueId())
                .whenComplete((stats, exception) -> displayStatistics(viewer, target, stats, exception));
        return true;
    }

    private void displayStatistics(
            Player viewer,
            Player target,
            DatabaseService.PlayerStatistics stats,
            Throwable exception
    ) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (!viewer.isOnline()) {
                    return;
                }
                if (exception != null) {
                    plugin.getLogger().log(Level.SEVERE,
                            "Could not load statistics for " + target.getUniqueId(), exception);
                    viewer.sendMessage(plugin.message("stats-load-failed"));
                    return;
                }
                viewer.sendMessage(plugin.message("stats-header")
                        .append(Component.text(" " + target.getName())));
                viewer.sendMessage(plugin.message("stats-values")
                        .append(Component.text(" " + stats.kills() + " / " + stats.deaths()
                                + " / " + stats.wins() + " / " + stats.losses())));
            });
        } catch (RuntimeException schedulerException) {
            plugin.getLogger().log(Level.SEVERE,
                    "Could not schedule statistics display for " + target.getUniqueId(),
                    schedulerException);
        }
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return Bukkit.getOnlinePlayers().stream()
                .map(target -> target.getName())
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                .toList();
    }
}
