package com.pvp.practice.party;

import com.pvp.practice.PracticeTournamentPlugin;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Locale;

public final class PartyCommand implements CommandExecutor {
    private final PracticeTournamentPlugin plugin;
    private final PartyService partyService;

    public PartyCommand(PracticeTournamentPlugin plugin, PartyService partyService) {
        this.plugin = plugin;
        this.partyService = partyService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.message("players-only"));
            return true;
        }
        if (args.length == 0) {
            partyService.sendHelp(player);
            return true;
        }

        String subcommand = args[0].toLowerCase(Locale.ROOT);
        switch (subcommand) {
            case "create", "crear" -> {
                if (args.length != 1) return invalid(player);
                partyService.create(player);
            }
            case "invite", "invitar" -> {
                if (args.length != 2) return invalid(player);
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    partyService.sendTargetNotFound(player);
                } else {
                    partyService.invite(player, target);
                }
            }
            case "accept", "aceptar" -> {
                if (args.length != 1) return invalid(player);
                partyService.accept(player);
            }
            case "decline", "reject", "rechazar" -> {
                if (args.length != 1) return invalid(player);
                partyService.decline(player);
            }
            case "kick", "expulsar" -> {
                if (args.length != 2) return invalid(player);
                partyService.kick(player, args[1]);
            }
            case "leave", "salir" -> {
                if (args.length != 1) return invalid(player);
                partyService.leave(player);
            }
            case "transfer", "transferir" -> {
                if (args.length != 2) return invalid(player);
                partyService.transfer(player, args[1]);
            }
            case "disband", "disolver" -> {
                if (args.length != 1) return invalid(player);
                partyService.disband(player);
            }
            case "list", "members", "listar", "miembros" -> {
                if (args.length != 1) return invalid(player);
                partyService.showMembers(player);
            }
            case "privacy", "privacidad" -> {
                if (args.length != 2) return invalid(player);
                if (args[1].equalsIgnoreCase("public") || args[1].equalsIgnoreCase("publica")) {
                    partyService.setPublic(player, true);
                } else if (args[1].equalsIgnoreCase("private") || args[1].equalsIgnoreCase("privada")) {
                    partyService.setPublic(player, false);
                } else {
                    return invalid(player);
                }
            }
            case "join", "unirse" -> {
                if (args.length != 2) return invalid(player);
                Player leader = Bukkit.getPlayerExact(args[1]);
                if (leader == null) {
                    partyService.sendTargetNotFound(player);
                } else {
                    partyService.joinPublic(player, leader);
                }
            }
            case "invites", "invitaciones" -> {
                if (args.length != 2) return invalid(player);
                if (args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("si")) {
                    partyService.setInvitationsEnabled(player, true);
                } else if (args[1].equalsIgnoreCase("off") || args[1].equalsIgnoreCase("no")) {
                    partyService.setInvitationsEnabled(player, false);
                } else {
                    return invalid(player);
                }
            }
            default -> {
                partyService.sendUnknownSubcommand(player);
            }
        }
        return true;
    }

    private boolean invalid(Player player) {
        partyService.sendHelp(player);
        return true;
    }
}
