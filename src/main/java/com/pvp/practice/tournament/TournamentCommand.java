package com.pvp.practice.tournament;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.kit.KitService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

public final class TournamentCommand implements CommandExecutor, TabCompleter {
    private static final String ADMIN_PERMISSION = "practice.admin.tournament";
    private final PracticeTournamentPlugin plugin;
    private final TournamentService tournamentService;
    private final KitService kitService;

    public TournamentCommand(
            PracticeTournamentPlugin plugin,
            TournamentService tournamentService,
            KitService kitService
    ) {
        this.plugin = plugin;
        this.tournamentService = tournamentService;
        this.kitService = kitService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 3 && args[0].equalsIgnoreCase("crear")) {
            if (!requireAdmin(sender)) {
                return true;
            }
            tournamentService.create(sender, args[1], args[2]);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("entrar")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(plugin.message("players-only"));
                return true;
            }
            tournamentService.join(player, args[1]);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("salir")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(plugin.message("players-only"));
                return true;
            }
            tournamentService.leave(player, args[1]);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("iniciar")) {
            if (!requireAdmin(sender)) {
                return true;
            }
            tournamentService.start(sender, args[1]);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("reanudar")) {
            if (!requireAdmin(sender)) {
                return true;
            }
            tournamentService.resume(sender, args[1]);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("cancelar")) {
            if (!requireAdmin(sender)) {
                return true;
            }
            tournamentService.cancel(sender, args[1]);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("estado")) {
            tournamentService.showStatus(sender, args[1]);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("cuadro")) {
            tournamentService.showBracket(sender, args[1]);
            return true;
        }
        sender.sendMessage(plugin.message("tournament-help"));
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return List.of("crear", "entrar", "salir", "iniciar", "reanudar",
                            "cancelar", "estado", "cuadro")
                    .stream()
                    .filter(value -> value.startsWith(prefix))
                    .toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("crear")) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return kitService.getEnabledIds().stream()
                    .filter(id -> id.startsWith(prefix) && kitService.isCompatible(id, "1v1"))
                    .toList();
        }
        if (args.length == 2) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return tournamentService.getTournamentNames().stream()
                    .filter(name -> name.startsWith(prefix))
                    .toList();
        }
        return List.of();
    }

    private boolean requireAdmin(CommandSender sender) {
        if (sender.hasPermission(ADMIN_PERMISSION)) {
            return true;
        }
        sender.sendMessage(plugin.message("no-permission"));
        return false;
    }
}
