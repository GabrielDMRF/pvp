package com.pvp.practice.friend;

import com.pvp.practice.PracticeTournamentPlugin;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

public final class FriendCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBCOMMANDS = List.of(
            "invitar", "aceptar", "rechazar", "eliminar", "lista");

    private final PracticeTournamentPlugin plugin;
    private final FriendService friendService;

    public FriendCommand(PracticeTournamentPlugin plugin, FriendService friendService) {
        this.plugin = plugin;
        this.friendService = friendService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.message("players-only"));
            return true;
        }
        if (args.length == 1 && isList(args[0])) {
            friendService.list(player);
            return true;
        }
        if (args.length != 2) {
            player.sendMessage(plugin.message("friends-help"));
            return true;
        }

        String subcommand = args[0].toLowerCase(Locale.ROOT);
        switch (subcommand) {
            case "invite", "add", "invitar", "agregar" -> {
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    player.sendMessage(plugin.message("friend-player-unavailable"));
                } else {
                    friendService.invite(player, target);
                }
            }
            case "accept", "aceptar" -> friendService.accept(player, args[1]);
            case "decline", "reject", "rechazar" -> friendService.decline(player, args[1]);
            case "remove", "delete", "eliminar", "quitar" -> friendService.remove(player, args[1]);
            default -> player.sendMessage(plugin.message("friends-help"));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {
        if (!(sender instanceof Player player)) {
            return List.of();
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        if (args.length == 1) {
            return SUBCOMMANDS.stream().filter(value -> value.startsWith(prefix)).toList();
        }
        if (args.length == 2 && List.of("invite", "add", "invitar", "agregar").contains(
                args[0].toLowerCase(Locale.ROOT))) {
            return Bukkit.getOnlinePlayers().stream()
                    .filter(target -> !target.equals(player))
                    .map(target -> target.getName())
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        return List.of();
    }

    private boolean isList(String value) {
        return value.equalsIgnoreCase("list")
                || value.equalsIgnoreCase("lista")
                || value.equalsIgnoreCase("listar");
    }
}
