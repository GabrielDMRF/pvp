package com.pvp.practice.service;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.event.HotbarToolUseEvent;
import com.pvp.practice.kit.KitService;
import com.pvp.practice.match.DuelService;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

public final class HotbarMenuListener implements Listener {
    private static final int MENU_SIZE = 54;

    private final PracticeTournamentPlugin plugin;
    private final KitService kitService;
    private final DuelService duelService;
    private final NamespacedKey kitActionKey;
    private final NamespacedKey menuActionKey;

    public HotbarMenuListener(
            PracticeTournamentPlugin plugin,
            KitService kitService,
            DuelService duelService
    ) {
        this.plugin = plugin;
        this.kitService = kitService;
        this.duelService = duelService;
        this.kitActionKey = new NamespacedKey(plugin, "queue_kit");
        this.menuActionKey = new NamespacedKey(plugin, "practice_menu_action");
    }

    @EventHandler
    public void onToolUse(HotbarToolUseEvent event) {
        Player player = event.getPlayer();
        switch (event.getToolId()) {
            case "mode_selector" -> openMainMenu(player);
            case "profile" -> openProfileMenu(player);
            case "leaderboards" -> openLeaderboardMenu(player);
            case "settings" -> openSettingsMenu(player);
            case "party" -> openPartyMenu(player);
            case "friends" -> openFriendsMenu(player);
            case "tournaments" -> openTournamentMenu(player);
            case "leave_session" -> leaveActivity(player);
            case "spawn" -> executeCommand(player, "spawn");
            default -> plugin.getLogger().warning("No hotbar action is registered for tool '"
                    + event.getToolId() + "'");
        }
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        InventoryHolder holder = top.getHolder();
        if (holder instanceof PageHolder page) {
            event.setCancelled(true);
            if (event.getClickedInventory() == top && event.getWhoClicked() instanceof Player player) {
                page.run(event.getRawSlot(), player);
            }
            return;
        }
        if (!(holder instanceof QueueMenuHolder)
                && !(holder instanceof FfaMenuHolder)
                && !(holder instanceof ModeMenuHolder)
                && !(holder instanceof ProfileMenuHolder)
                && !(holder instanceof SettingsMenuHolder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || !clicked.hasItemMeta()) {
            return;
        }
        if (holder instanceof QueueMenuHolder) {
            String kitId = clicked.getItemMeta().getPersistentDataContainer()
                    .get(kitActionKey, PersistentDataType.STRING);
            if (kitId != null) {
                player.closeInventory();
                duelService.joinQueue(player, kitId);
            }
            return;
        }
        if (holder instanceof FfaMenuHolder) {
            String kitId = clicked.getItemMeta().getPersistentDataContainer()
                    .get(kitActionKey, PersistentDataType.STRING);
            if (kitId != null) {
                player.closeInventory();
                plugin.getFfaService().join(player, kitId);
            }
            return;
        }
        String action = clicked.getItemMeta().getPersistentDataContainer()
                .get(menuActionKey, PersistentDataType.STRING);
        if (action == null) return;
        player.closeInventory();
        switch (action) {
            case "mode_1v1" -> openQueueMenu(player);
            case "mode_ffa" -> openFfaMenu(player);
            case "profile_stats" -> executeCommand(player, "stats");
            case "profile_friends" -> executeCommand(player, "friends", "lista");
            case "profile_leaderboard" -> executeCommand(player, "top", "1v1");
            case "settings_party_invites" -> togglePartyInvitations(player);
            default -> plugin.getLogger().warning("Unknown menu action '" + action + "'");
        }
    }

    @EventHandler
    public void onMenuDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof PageHolder
                || holder instanceof QueueMenuHolder
                || holder instanceof FfaMenuHolder
                || holder instanceof ModeMenuHolder
                || holder instanceof ProfileMenuHolder
                || holder instanceof SettingsMenuHolder) {
            event.setCancelled(true);
        }
    }

    private void openProfileMenu(Player player) {
        openPage(player, "Perfil", List.of(
                option(Material.PLAYER_HEAD, "Mis estadísticas",
                        "Consulta tus bajas, muertes, victorias y derrotas.",
                        selectingPlayer -> executeCommand(selectingPlayer, "stats")),
                option(Material.GOLDEN_APPLE, "Mis amistades",
                        "Consulta quién está conectado.",
                        selectingPlayer -> plugin.getFriendService().list(selectingPlayer)),
                option(Material.GOLD_INGOT, "Clasificación 1v1", "Mejores resultados individuales.",
                        selectingPlayer -> executeCommand(selectingPlayer, "top", "1v1")),
                option(Material.IRON_SWORD, "Clasificación 2v2", "Mejores resultados de grupos.",
                        selectingPlayer -> executeCommand(selectingPlayer, "top", "2v2")),
                option(Material.DIAMOND_SWORD, "Clasificación 3v3", "Mejores resultados de grupos.",
                        selectingPlayer -> executeCommand(selectingPlayer, "top", "3v3")),
                option(Material.TRIDENT, "Clasificación FFA", "Mejores resultados individuales.",
                        selectingPlayer -> executeCommand(selectingPlayer, "top", "ffa")),
                option(Material.SHIELD, "Clasificación FFA por equipos",
                        "Mejores resultados de grupos.",
                        selectingPlayer -> executeCommand(selectingPlayer, "top", "team_ffa"))
        ), this::openMainMenu);
    }

    private void openLeaderboardMenu(Player player) {
        openPage(player, "Clasificaciones", List.of(
                option(Material.GOLD_INGOT, "1v1", "Mejores resultados individuales.",
                        selectingPlayer -> executeCommand(selectingPlayer, "top", "1v1")),
                option(Material.IRON_SWORD, "2v2", "Mejores resultados de grupos.",
                        selectingPlayer -> executeCommand(selectingPlayer, "top", "2v2")),
                option(Material.DIAMOND_SWORD, "3v3", "Mejores resultados de grupos.",
                        selectingPlayer -> executeCommand(selectingPlayer, "top", "3v3")),
                option(Material.TRIDENT, "FFA individual", "Mejores resultados individuales.",
                        selectingPlayer -> executeCommand(selectingPlayer, "top", "ffa")),
                option(Material.SHIELD, "FFA por equipos", "Mejores resultados de grupos.",
                        selectingPlayer -> executeCommand(selectingPlayer, "top", "team_ffa"))
        ), this::openMainMenu);
    }

    private void openModeMenu(Player player) {
        openPage(player, "Modos de práctica", List.of(
                option(Material.IRON_SWORD, "Cola 1v1", "Busca un rival para un duelo individual.",
                        this::openQueueMenu),
                option(Material.DIAMOND_SWORD, "FFA individual", "Elige un kit y entra a luchar.",
                        this::openFfaMenu),
                option(Material.CROSSBOW, "Modos por equipos", "Retos de grupo y FFA por equipos.",
                        this::openTeamModesMenu),
                option(Material.WRITABLE_BOOK, "Retos pendientes",
                        "Acepta o rechaza retos individuales y de grupo.",
                        this::openChallengeMenu)
        ), this::openMainMenu);
    }

    private void openChallengeMenu(Player player) {
        openPage(player, "Retos pendientes", List.of(
                option(Material.LIME_DYE, "Aceptar reto 1v1",
                        "Acepta el reto individual pendiente.",
                        selectingPlayer -> duelService.accept(selectingPlayer)),
                option(Material.RED_DYE, "Rechazar reto 1v1",
                        "Rechaza el reto individual pendiente.",
                        selectingPlayer -> duelService.deny(selectingPlayer)),
                option(Material.LIME_DYE, "Aceptar reto de grupo",
                        "Acepta el reto 2v2 o 3v3 pendiente.",
                        selectingPlayer -> plugin.getTeamDuelService().accept(selectingPlayer)),
                option(Material.RED_DYE, "Rechazar reto de grupo",
                        "Rechaza el reto 2v2 o 3v3 pendiente.",
                        selectingPlayer -> plugin.getTeamDuelService().deny(selectingPlayer))
        ), this::openMainMenu);
    }

    private void openMainMenu(Player player) {
        openPage(player, "Menú de práctica", List.of(
                option(Material.COMPASS, "Modos de práctica", "Colas 1v1, FFA y modos por equipos.",
                        this::openModeMenu),
                option(Material.WHITE_BANNER, "Grupo", "Invita y administra a tu grupo.",
                        this::openPartyMenu),
                option(Material.GOLDEN_APPLE, "Amistades", "Invita jugadores y revisa solicitudes.",
                        this::openFriendsMenu),
                option(Material.NETHER_STAR, "Torneos", "Inscríbete y consulta cuadros.",
                        this::openTournamentMenu),
                option(Material.WRITABLE_BOOK, "Retos pendientes",
                        "Acepta o rechaza retos individuales y de grupo.",
                        this::openChallengeMenu),
                option(Material.PLAYER_HEAD, "Perfil", "Estadísticas, amistades y clasificación.",
                        this::openProfileMenu),
                option(Material.REDSTONE_TORCH, "Ajustes", "Cambia tus preferencias.",
                        this::openSettingsMenu),
                option(Material.BOOK, "Clasificación", "Consulta las mejores posiciones.",
                        this::openLeaderboardMenu),
                option(Material.BARRIER, "Salir de actividad", "Sal de una cola o sesión FFA.",
                        this::leaveActivity),
                option(Material.OAK_DOOR, "Volver al spawn", "Regresa a la zona principal.",
                        playerIn -> executeCommand(playerIn, "spawn"))
        ), null);
    }

    private void openTeamModesMenu(Player player) {
        openPage(player, "Modos por equipos", List.of(
                option(Material.IRON_AXE, "Reto de grupo 2v2 / 3v3",
                        "Elige al líder rival y después el kit.",
                        this::openTeamDuelTargetsMenu),
                option(Material.SHIELD, "FFA por equipos",
                        "Entra con tu grupo a una sesión compartida.",
                        this::openTeamFfaMenu)
        ), this::openModeMenu);
    }

    private void openTeamDuelTargetsMenu(Player player) {
        var ownParty = plugin.getPartyService().getParty(player.getUniqueId());
        if (ownParty == null || !ownParty.leaderId().equals(player.getUniqueId())) {
            player.sendMessage(plugin.message("team-duel-leaders-only"));
            return;
        }
        int size = ownParty.members().size();
        if (size < 2 || size > 3) {
            player.sendMessage(plugin.message("team-duel-size-mismatch"));
            return;
        }

        List<PageOption> options = Bukkit.getOnlinePlayers().stream()
                .filter(target -> !target.getUniqueId().equals(player.getUniqueId()))
                .filter(target -> plugin.getPartyService().isLeader(target.getUniqueId()))
                .filter(target -> {
                    var targetParty = plugin.getPartyService().getParty(target.getUniqueId());
                    return targetParty != null && targetParty.members().size() == size
                            && !targetParty.id().equals(ownParty.id());
                })
                .sorted(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER))
                .map(target -> option(Material.PLAYER_HEAD, target.getName(),
                        "Reto de grupo " + size + "v" + size,
                        selectingPlayer -> openTeamDuelKitMenu(selectingPlayer, target.getUniqueId(), size)))
                .toList();
        if (options.isEmpty()) {
            options = List.of(option(Material.BARRIER, "No hay grupos compatibles conectados.",
                    "Necesitas un líder con un grupo del mismo tamaño.", ignored -> { }));
        }
        openPage(player, "Elige al grupo rival", options, this::openTeamModesMenu);
    }

    private void openTeamDuelKitMenu(Player player, UUID targetId, int size) {
        Player target = Bukkit.getPlayer(targetId);
        if (target == null) {
            player.sendMessage(plugin.message("duel-player-unavailable"));
            return;
        }
        String modeId = size + "v" + size;
        List<PageOption> options = compatibleKitOptions(modeId, Material.IRON_SWORD,
                "Enviar reto de grupo " + modeId, (selectingPlayer, kitId) -> {
                    Player currentTarget = Bukkit.getPlayer(targetId);
                    if (currentTarget == null) {
                        selectingPlayer.sendMessage(plugin.message("duel-player-unavailable"));
                        return;
                    }
                    plugin.getTeamDuelService().challenge(selectingPlayer, currentTarget, kitId);
                });
        openPage(player, "Kits para " + modeId, options, this::openTeamDuelTargetsMenu);
    }

    private void openTeamFfaMenu(Player player) {
        List<PageOption> options = compatibleKitOptions("team_ffa", Material.SHIELD,
                "Entrar con tu grupo", (selectingPlayer, kitId) ->
                        plugin.getTeamFfaService().join(selectingPlayer, kitId));
        openPage(player, "Kits de FFA por equipos", options, this::openTeamModesMenu);
    }

    private List<PageOption> compatibleKitOptions(
            String modeId,
            Material material,
            String description,
            KitSelection selection
    ) {
        List<String> kits = new ArrayList<>(kitService.getEnabledIds());
        kits.sort(Comparator.naturalOrder());
        List<PageOption> options = kits.stream()
                .filter(kitId -> kitService.isCompatible(kitId, modeId))
                .map(kitId -> option(material, kitId, description,
                        player -> selection.select(player, kitId)))
                .toList();
        if (options.isEmpty()) {
            return List.of(option(Material.BARRIER, "No hay kits compatibles",
                    "Configura un kit compatible para este modo.", ignored -> { }));
        }
        return options;
    }

    private void openPartyMenu(Player player) {
        var party = plugin.getPartyService().getParty(player.getUniqueId());
        List<PageOption> options = new ArrayList<>();
        options.add(option(Material.LIME_BANNER, "Crear grupo", "Crea un grupo nuevo.",
                selectingPlayer -> plugin.getPartyService().create(selectingPlayer)));
        options.add(option(Material.WRITABLE_BOOK, "Aceptar invitación",
                "Acepta una invitación pendiente.",
                selectingPlayer -> plugin.getPartyService().accept(selectingPlayer)));
        options.add(option(Material.RED_DYE, "Rechazar invitación",
                "Rechaza una invitación pendiente.",
                selectingPlayer -> plugin.getPartyService().decline(selectingPlayer)));
        options.add(option(Material.PLAYER_HEAD, "Invitar jugador conectado",
                "Elige a quién invitar.", this::openPartyInviteMenu));
        options.add(option(Material.PAPER, "Ver integrantes", "Muestra los miembros de tu grupo.",
                selectingPlayer -> plugin.getPartyService().showMembers(selectingPlayer)));

        if (party != null) {
            options.add(option(Material.OAK_DOOR, "Salir del grupo", "Abandona tu grupo actual.",
                    selectingPlayer -> plugin.getPartyService().leave(selectingPlayer)));
            if (party.leaderId().equals(player.getUniqueId())) {
                options.add(option(party.isPublic() ? Material.LIME_DYE : Material.GRAY_DYE,
                        party.isPublic() ? "Grupo público" : "Grupo privado",
                        "Pulsa para cambiar la privacidad.",
                        selectingPlayer -> plugin.getPartyService().setPublic(
                                selectingPlayer, !party.isPublic())));
                options.add(option(Material.IRON_SWORD, "Administrar integrantes",
                        "Expulsa miembros o transfiere liderazgo.",
                        this::openPartyMembersMenu));
                options.add(option(Material.TNT, "Disolver grupo",
                        "Abre la confirmación de disolución.",
                        this::openDisbandConfirmation));
            }
        }
        openPage(player, "Grupo", options, this::openMainMenu);
    }

    private void openPartyInviteMenu(Player player) {
        List<PageOption> options = onlinePlayerOptions(player, "Invitar al grupo", (inviter, target) ->
                plugin.getPartyService().invite(inviter, target));
        openPage(player, "Invitar al grupo", options, this::openPartyMenu);
    }

    private void openPartyMembersMenu(Player player) {
        var party = plugin.getPartyService().getParty(player.getUniqueId());
        if (party == null || !party.leaderId().equals(player.getUniqueId())) {
            plugin.getPartyService().showMembers(player);
            return;
        }
        List<PageOption> options = party.members().stream()
                .filter(memberId -> !memberId.equals(player.getUniqueId()))
                .map(memberId -> Bukkit.getPlayer(memberId))
                .filter(member -> member != null && member.isOnline())
                .sorted(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER))
                .map(member -> option(Material.PLAYER_HEAD, member.getName(),
                        "Selecciona para ver acciones de líder.",
                        selectingPlayer -> openPartyMemberActions(selectingPlayer, member.getName())))
                .toList();
        if (options.isEmpty()) {
            options = List.of(option(Material.BARRIER, "No hay integrantes para administrar.",
                    "Invita jugadores desde el menú de grupo.", ignored -> { }));
        }
        openPage(player, "Administrar integrantes", options, this::openPartyMenu);
    }

    private void openPartyMemberActions(Player player, String memberName) {
        openPage(player, "Integrante: " + memberName, List.of(
                option(Material.RED_DYE, "Expulsar del grupo",
                        "Quita a " + memberName + " del grupo.",
                        selectingPlayer -> plugin.getPartyService().kick(selectingPlayer, memberName)),
                option(Material.GOLD_INGOT, "Transferir liderazgo",
                        "Entrega el liderazgo a " + memberName + ".",
                        selectingPlayer -> plugin.getPartyService().transfer(selectingPlayer, memberName))
        ), this::openPartyMembersMenu);
    }

    private void openDisbandConfirmation(Player player) {
        openPage(player, "¿Disolver el grupo?", List.of(
                option(Material.TNT, "Sí, disolver el grupo",
                        "Esta acción expulsa a todos los integrantes.",
                        selectingPlayer -> plugin.getPartyService().disband(selectingPlayer)),
                option(Material.BARRIER, "Cancelar", "Conservar el grupo.",
                        this::openPartyMenu)
        ), this::openPartyMenu);
    }

    private void openFriendsMenu(Player player) {
        List<PageOption> options = new ArrayList<>();
        options.add(option(Material.GOLDEN_APPLE, "Invitar amistad",
                "Envía una solicitud a alguien conectado.", this::openFriendInviteMenu));
        options.add(option(Material.BOOK, "Ver amistades",
                "Consulta tus amistades y quién está conectado.",
                selectingPlayer -> plugin.getFriendService().list(selectingPlayer)));
        List<String> requests = plugin.getFriendService().pendingRequestNames(player.getUniqueId());
        for (String requesterName : requests) {
            options.add(option(Material.WRITABLE_BOOK, "Solicitud: " + requesterName,
                    "Pulsa para aceptar o rechazar.", selectingPlayer ->
                            openFriendRequestActions(selectingPlayer, requesterName)));
        }
        if (requests.isEmpty()) {
            options.add(option(Material.GRAY_DYE, "Sin solicitudes pendientes",
                    "Las solicitudes entrantes aparecerán aquí.", ignored -> { }));
        }
        openPage(player, "Amistades", options, this::openMainMenu);
    }

    private void openFriendInviteMenu(Player player) {
        List<PageOption> options = onlinePlayerOptions(player, "Enviar solicitud de amistad", (sender, target) ->
                plugin.getFriendService().invite(sender, target));
        openPage(player, "Invitar amistad", options, this::openFriendsMenu);
    }

    private void openFriendRequestActions(Player player, String requesterName) {
        openPage(player, "Solicitud de " + requesterName, List.of(
                option(Material.LIME_DYE, "Aceptar", "Añadir a tus amistades.",
                        selectingPlayer -> plugin.getFriendService().accept(selectingPlayer, requesterName)),
                option(Material.RED_DYE, "Rechazar", "Rechazar esta solicitud.",
                        selectingPlayer -> plugin.getFriendService().decline(selectingPlayer, requesterName))
        ), this::openFriendsMenu);
    }

    private void openTournamentMenu(Player player) {
        List<String> names = plugin.getTournamentService().getTournamentNames().stream()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
        List<PageOption> options = names.stream()
                .map(name -> option(Material.NETHER_STAR, name,
                        "Inscripción, estado y cuadro.", selectingPlayer ->
                                openTournamentActions(selectingPlayer, name)))
                .toList();
        if (options.isEmpty()) {
            options = List.of(option(Material.BARRIER, "No hay torneos disponibles",
                    "Vuelve a revisar cuando haya torneos creados.", ignored -> { }));
        }
        openPage(player, "Torneos", options, this::openMainMenu);
    }

    private void openTournamentActions(Player player, String tournamentName) {
        openPage(player, "Torneo: " + tournamentName, List.of(
                option(Material.LIME_DYE, "Inscribirme", "Unirse al torneo.",
                        selectingPlayer -> plugin.getTournamentService().join(selectingPlayer, tournamentName)),
                option(Material.RED_DYE, "Retirar inscripción", "Salir de un torneo abierto.",
                        selectingPlayer -> plugin.getTournamentService().leave(selectingPlayer, tournamentName)),
                option(Material.PAPER, "Ver estado", "Consulta el estado y participantes.",
                        selectingPlayer -> plugin.getTournamentService().showStatus(
                                selectingPlayer, tournamentName)),
                option(Material.BOOK, "Ver cuadro", "Muestra las rondas del torneo.",
                        selectingPlayer -> plugin.getTournamentService().showBracket(
                                selectingPlayer, tournamentName))
        ), this::openTournamentMenu);
    }

    private List<PageOption> onlinePlayerOptions(
            Player viewer,
            String description,
            PlayerSelection selection
    ) {
        List<PageOption> options = Bukkit.getOnlinePlayers().stream()
                .filter(target -> !target.getUniqueId().equals(viewer.getUniqueId()))
                .sorted(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER))
                .map(target -> option(Material.PLAYER_HEAD, target.getName(), description,
                        selectingPlayer -> {
                            Player currentTarget = Bukkit.getPlayer(target.getUniqueId());
                            if (currentTarget == null) {
                                selectingPlayer.sendMessage(plugin.message("friend-player-unavailable"));
                                return;
                            }
                            selection.select(selectingPlayer, currentTarget);
                        }))
                .toList();
        if (options.isEmpty()) {
            return List.of(option(Material.BARRIER, "No hay jugadores conectados",
                    "Inténtalo de nuevo cuando haya más jugadores.", ignored -> { }));
        }
        return options;
    }

    private void leaveActivity(Player player) {
        UUID playerId = player.getUniqueId();
        if (plugin.getTeamFfaService().isInTeamFfa(playerId)) {
            plugin.getTeamFfaService().leave(player);
        } else if (plugin.getFfaService().isInFfa(playerId)) {
            plugin.getFfaService().leave(player);
        } else if (duelService.isQueued(playerId)) {
            duelService.leaveQueue(player);
        } else if (duelService.isInMatch(playerId)
                || plugin.getTeamDuelService().isInMatch(playerId)) {
            player.sendMessage(plugin.message("hotbar-match-cannot-leave"));
        } else {
            player.sendMessage(plugin.message("hotbar-nothing-to-leave"));
        }
    }

    private PageOption option(
            Material material,
            String name,
            String description,
            Consumer<Player> action
    ) {
        return new PageOption(material, name, description, action);
    }

    private void openPage(
            Player player,
            String title,
            List<PageOption> options,
            Consumer<Player> backAction
    ) {
        openPage(player, title, options, backAction, 0);
    }

    private void openPage(
            Player player,
            String title,
            List<PageOption> options,
            Consumer<Player> backAction,
            int requestedPage
    ) {
        int pageCount = Math.max(1, (options.size() + 27) / 28);
        int pageIndex = Math.max(0, Math.min(requestedPage, pageCount - 1));
        PageHolder holder = new PageHolder();
        Inventory inventory = Bukkit.createInventory(holder, 54, Component.text(title));
        holder.setInventory(inventory);
        fillMenu(inventory);

        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25,
                28, 29, 30, 31, 32, 33, 34, 37, 38, 39, 40, 41, 42, 43};
        int first = pageIndex * slots.length;
        int last = Math.min(first + slots.length, options.size());
        for (int index = first; index < last; index++) {
            int slot = slots[index - first];
            PageOption option = options.get(index);
            inventory.setItem(slot, displayItem(option.material(), option.name(), option.description()));
            holder.addAction(slot, option.action());
        }

        if (backAction != null) {
            addPageButton(holder, inventory, 45, Material.OAK_DOOR, "Volver",
                    "Regresar al menú anterior.", backAction);
        }
        if (pageIndex > 0) {
            addPageButton(holder, inventory, 48, Material.ARROW, "Página anterior",
                    "Ver las opciones previas.", selectingPlayer ->
                            openPage(selectingPlayer, title, options, backAction, pageIndex - 1));
        }
        if (pageCount > 1) {
            inventory.setItem(49, displayItem(Material.PAPER,
                    "Página " + (pageIndex + 1) + " de " + pageCount,
                    "Usa las flechas para navegar."));
        }
        if (pageIndex + 1 < pageCount) {
            addPageButton(holder, inventory, 50, Material.ARROW, "Página siguiente",
                    "Ver más opciones.", selectingPlayer ->
                            openPage(selectingPlayer, title, options, backAction, pageIndex + 1));
        }
        player.openInventory(inventory);
    }

    private void addPageButton(
            PageHolder holder,
            Inventory inventory,
            int slot,
            Material material,
            String name,
            String description,
            Consumer<Player> action
    ) {
        inventory.setItem(slot, displayItem(material, name, description));
        holder.addAction(slot, action);
    }

    private ItemStack displayItem(Material material, String name, String description) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(name));
        meta.lore(List.of(Component.text(description)));
        item.setItemMeta(meta);
        return item;
    }

    private record PageOption(
            Material material,
            String name,
            String description,
            Consumer<Player> action
    ) {
    }

    @FunctionalInterface
    private interface KitSelection {
        void select(Player player, String kitId);
    }

    @FunctionalInterface
    private interface PlayerSelection {
        void select(Player player, Player target);
    }

    private static final class PageHolder implements InventoryHolder {
        private final Map<Integer, Consumer<Player>> actions = new HashMap<>();
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        private void addAction(int slot, Consumer<Player> action) {
            actions.put(slot, action);
        }

        private void run(int slot, Player player) {
            Consumer<Player> action = actions.get(slot);
            if (action == null) {
                return;
            }
            player.closeInventory();
            action.accept(player);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private void openSettingsMenu(Player player) {
        boolean enabled = plugin.getPartyService().isInvitationsEnabled(player.getUniqueId());
        openPage(player, "Ajustes", List.of(
                option(enabled ? Material.LIME_DYE : Material.GRAY_DYE,
                        "Invitaciones de grupo: " + (enabled ? "activadas" : "bloqueadas"),
                        "Pulsa para cambiar esta preferencia. Se guarda en tu perfil.",
                        this::togglePartyInvitations)
        ), this::openMainMenu);
    }

    private ItemStack menuItem(Material material, String name, String description, String action) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(name));
        meta.lore(List.of(Component.text(description)));
        meta.getPersistentDataContainer().set(menuActionKey, PersistentDataType.STRING, action);
        item.setItemMeta(meta);
        return item;
    }

    private void executeCommand(Player player, String commandName, String... args) {
        org.bukkit.command.PluginCommand command = plugin.getCommand(commandName);
        if (command == null) {
            plugin.getLogger().severe("Required command is missing from plugin.yml: " + commandName);
            return;
        }
        command.execute(player, commandName, args);
    }

    private void togglePartyInvitations(Player player) {
        boolean enabled = plugin.getPartyService().isInvitationsEnabled(player.getUniqueId());
        plugin.getPartyService().setInvitationsEnabled(player, !enabled)
                .whenComplete((ignored, exception) -> {
                    try {
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (player.isOnline()) {
                                openSettingsMenu(player);
                            }
                        });
                    } catch (RuntimeException schedulerException) {
                        plugin.getLogger().severe("Could not reopen player settings after saving");
                        plugin.getLogger().log(java.util.logging.Level.SEVERE,
                                "Could not schedule settings menu update", schedulerException);
                    }
                });
    }

    private void openQueueMenu(Player player) {
        QueueMenuHolder holder = new QueueMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, MENU_SIZE, Component.text("Cola 1v1"));
        holder.setInventory(inventory);

        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta fillerMeta = filler.getItemMeta();
        fillerMeta.displayName(Component.text(" "));
        filler.setItemMeta(fillerMeta);
        for (int slot = 0; slot < MENU_SIZE; slot++) {
            inventory.setItem(slot, filler);
        }

        List<String> kits = new ArrayList<>(kitService.getEnabledIds());
        kits.sort(Comparator.naturalOrder());
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25,
                28, 29, 30, 31, 32, 33, 34, 37, 38, 39, 40, 41, 42, 43};
        int slotIndex = 0;
        for (String kitId : kits) {
            if (!kitService.isCompatible(kitId, "1v1")) {
                continue;
            }
            if (slotIndex >= slots.length) {
                plugin.getLogger().warning("Not all compatible kits fit in the hotbar queue menu");
                break;
            }
            ItemStack choice = new ItemStack(Material.IRON_SWORD);
            ItemMeta choiceMeta = choice.getItemMeta();
            choiceMeta.displayName(Component.text(kitId));
            choiceMeta.lore(List.of(Component.text("Pulsa para buscar un rival")));
            choiceMeta.getPersistentDataContainer()
                    .set(kitActionKey, PersistentDataType.STRING, kitId);
            choice.setItemMeta(choiceMeta);
            inventory.setItem(slots[slotIndex++], choice);
        }
        if (slotIndex == 0) {
            player.sendMessage(plugin.message("duel-no-compatible-kits"));
            return;
        }
        player.openInventory(inventory);
    }

    private void openFfaMenu(Player player) {
        FfaMenuHolder holder = new FfaMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, MENU_SIZE, Component.text("Kits FFA"));
        holder.setInventory(inventory);
        fillMenu(inventory);

        List<String> kits = new ArrayList<>(kitService.getEnabledIds());
        kits.sort(Comparator.naturalOrder());
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25,
                28, 29, 30, 31, 32, 33, 34, 37, 38, 39, 40, 41, 42, 43};
        int slotIndex = 0;
        for (String kitId : kits) {
            if (!kitService.isCompatible(kitId, "ffa")) {
                continue;
            }
            if (slotIndex >= slots.length) {
                plugin.getLogger().warning("Not all FFA-compatible kits fit in the hotbar menu");
                break;
            }
            ItemStack choice = new ItemStack(Material.DIAMOND_SWORD);
            ItemMeta choiceMeta = choice.getItemMeta();
            choiceMeta.displayName(Component.text(kitId));
            choiceMeta.lore(List.of(Component.text("Pulsa para entrar en FFA")));
            choiceMeta.getPersistentDataContainer()
                    .set(kitActionKey, PersistentDataType.STRING, kitId);
            choice.setItemMeta(choiceMeta);
            inventory.setItem(slots[slotIndex++], choice);
        }
        if (slotIndex == 0) {
            player.sendMessage(plugin.message("ffa-invalid-kit"));
            return;
        }
        player.openInventory(inventory);
    }

    private void fillMenu(Inventory inventory) {
        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta fillerMeta = filler.getItemMeta();
        fillerMeta.displayName(Component.text(" "));
        filler.setItemMeta(fillerMeta);
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private static final class QueueMenuHolder implements InventoryHolder {
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class FfaMenuHolder implements InventoryHolder {
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class ModeMenuHolder implements InventoryHolder {
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class ProfileMenuHolder implements InventoryHolder {
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class SettingsMenuHolder implements InventoryHolder {
        private Inventory inventory;

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
