package com.pvp.practice.match;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.kit.KitService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

public final class QueueCommand implements CommandExecutor, TabCompleter {
    private final PracticeTournamentPlugin plugin;
    private final DuelService duelService;
    private final KitService kitService;

    public QueueCommand(PracticeTournamentPlugin plugin, DuelService duelService, KitService kitService) {
        this.plugin = plugin;
        this.duelService = duelService;
        this.kitService = kitService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.message("players-only"));
            return true;
        }
        if (args.length == 1 && (args[0].equalsIgnoreCase("salir") || args[0].equalsIgnoreCase("leave"))) {
            duelService.leaveQueue(player);
            return true;
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("entrar") || args[0].equalsIgnoreCase("join"))) {
            duelService.joinQueue(player, args[1].toLowerCase(Locale.ROOT));
            return true;
        }
        player.sendMessage(plugin.message("queue-help"));
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {
        if (!(sender instanceof Player)) {
            return List.of();
        }
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return List.of("entrar", "salir").stream()
                    .filter(subcommand -> subcommand.startsWith(prefix))
                    .toList();
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("entrar")
                || args[0].equalsIgnoreCase("join"))) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return kitService.getEnabledIds().stream()
                    .filter(id -> id.startsWith(prefix) && kitService.isCompatible(id, "1v1"))
                    .toList();
        }
        return List.of();
    }
}
