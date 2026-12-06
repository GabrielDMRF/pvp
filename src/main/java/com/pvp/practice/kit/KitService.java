package com.pvp.practice.kit;

import com.pvp.practice.PracticeTournamentPlugin;
import com.pvp.practice.playerstate.PlayerStateManager;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

public final class KitService {
    private static final String[] ARMOR_KEYS = {"helmet", "chestplate", "leggings", "boots"};

    private final PracticeTournamentPlugin plugin;
    private final Map<String, KitDefinition> kits;

    public KitService(PracticeTournamentPlugin plugin) {
        this.plugin = plugin;
        File file = new File(plugin.getDataFolder(), "kits.yml");
        YamlConfiguration config = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection section = config.getConfigurationSection("kits");
        if (section == null) {
            throw new IllegalArgumentException("kits.yml is missing the kits section");
        }

        Map<String, KitDefinition> loaded = new HashMap<>();
        for (String id : section.getKeys(false)) {
            if (!id.matches("[a-zA-Z0-9_-]+")) {
                plugin.getLogger().severe("Invalid kit id at kits." + id
                        + ": use only letters, numbers, underscores, and hyphens");
                continue;
            }
            ConfigurationSection kit = section.getConfigurationSection(id);
            if (kit == null) {
                plugin.getLogger().severe("Invalid kit configuration at kits." + id);
                continue;
            }
            try {
                loaded.put(normalizeId(id), parseKit(id, kit));
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().severe("Invalid kit kits." + id + ": " + exception.getMessage());
            }
        }
        kits = Map.copyOf(loaded);
    }

    public Optional<KitDefinition> get(String id) {
        if (id == null) {
            return Optional.empty();
        }
        KitDefinition kit = kits.get(normalizeId(id));
        return kit != null && kit.enabled() ? Optional.of(kit) : Optional.empty();
    }

    public Set<String> getEnabledIds() {
        Set<String> enabledIds = new HashSet<>();
        for (KitDefinition kit : kits.values()) {
            if (kit.enabled()) {
                enabledIds.add(kit.id());
            }
        }
        return Set.copyOf(enabledIds);
    }

    public boolean isCompatible(String kitId, String modeId) {
        return get(kitId).map(kit -> kit.compatibleModes().contains(normalizeId(modeId))).orElse(false);
    }

    public boolean apply(Player player, String kitId, String modeId) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Kits must be applied on the server thread");
        }
        KitDefinition kit = get(kitId).orElse(null);
        if (kit == null) {
            plugin.getLogger().warning("Refused to apply missing or disabled kit '" + kitId + "' to "
                    + player.getUniqueId());
            return false;
        }
        if (!kit.compatibleModes().contains(normalizeId(modeId))) {
            plugin.getLogger().warning("Refused incompatible kit '" + kit.id() + "' for mode '"
                    + modeId + "' (player " + player.getUniqueId() + ")");
            return false;
        }

        player.getInventory().clear();
        player.getInventory().setArmorContents(kit.armor());
        player.getInventory().setItemInOffHand(kit.offhand());
        kit.items().forEach((slot, item) -> player.getInventory().setItem(slot, item.clone()));

        for (PotionEffect active : player.getActivePotionEffects()) {
            player.removePotionEffect(active.getType());
        }
        for (PotionEffect effect : kit.effects()) {
            player.addPotionEffect(effect);
        }
        double maximumHealth = player.getAttribute(Attribute.MAX_HEALTH) == null
                ? 20.0
                : player.getAttribute(Attribute.MAX_HEALTH).getValue();
        player.setHealth(Math.max(0.1, Math.min(kit.health(), maximumHealth)));
        player.setFoodLevel(kit.food());
        player.setSaturation(kit.saturation());
        player.setExhaustion(0.0f);
        player.updateInventory();
        return true;
    }

    public CompletableFuture<Boolean> enterSession(Player player, String kitId, String modeId) {
        if (!Bukkit.isPrimaryThread()) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Player session entry must start on the server thread"));
        }
        if (!isCompatible(kitId, modeId)) {
            plugin.getLogger().warning("Refused session entry with incompatible kit '" + kitId
                    + "' and mode '" + modeId + "' for " + player.getUniqueId());
            return CompletableFuture.completedFuture(false);
        }

        PlayerStateManager playerStates = plugin.getPlayerStateManager();
        return playerStates.beginSession(player).thenCompose(ignored -> {
            CompletableFuture<Boolean> result = new CompletableFuture<>();
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!player.isOnline()) {
                        result.complete(false);
                        return;
                    }
                    try {
                        if (apply(player, kitId, modeId)) {
                            result.complete(true);
                        } else {
                            playerStates.restoreIfPresent(player).whenComplete((restored, restoreException) -> {
                                if (restoreException != null) {
                                    result.completeExceptionally(restoreException);
                                } else {
                                    result.complete(false);
                                }
                            });
                        }
                    } catch (RuntimeException exception) {
                        playerStates.restoreIfPresent(player).whenComplete((restored, restoreException) -> {
                            if (restoreException != null) {
                                exception.addSuppressed(restoreException);
                            } else if (!Boolean.TRUE.equals(restored)) {
                                exception.addSuppressed(new IllegalStateException(
                                        "Player's saved state was not restored after kit application failed"));
                            }
                            plugin.getLogger().log(Level.SEVERE, "Kit application failed for "
                                    + player.getUniqueId() + " (kit " + kitId + ")", exception);
                            result.completeExceptionally(exception);
                        });
                    }
                });
            } catch (RuntimeException exception) {
                result.completeExceptionally(exception);
            }
            return result;
        });
    }

    public CompletableFuture<Boolean> leaveSession(Player player) {
        return plugin.getPlayerStateManager().restoreIfPresent(player);
    }

    private KitDefinition parseKit(String id, ConfigurationSection section) {
        boolean enabled = section.getBoolean("enabled", true);
        Set<String> modes = new HashSet<>();
        for (String mode : section.getStringList("compatible-modes")) {
            String normalized = normalizeId(mode);
            if (normalized.isBlank()) {
                throw new IllegalArgumentException("compatible-modes contains an empty mode id");
            }
            modes.add(normalized);
        }

        double health = section.getDouble("health", 20.0);
        if (!Double.isFinite(health) || health <= 0.0) {
            throw new IllegalArgumentException("health must be finite and greater than zero");
        }
        int food = section.getInt("food", 20);
        if (food < 0 || food > 20) {
            throw new IllegalArgumentException("food must be between 0 and 20");
        }
        float saturation = (float) section.getDouble("saturation", 20.0);
        if (!Float.isFinite(saturation) || saturation < 0 || saturation > 20) {
            throw new IllegalArgumentException("saturation must be between 0 and 20");
        }

        Map<Integer, ItemStack> items = new HashMap<>();
        List<Map<?, ?>> configuredItems = section.getMapList("items");
        for (int index = 0; index < configuredItems.size(); index++) {
            Map<?, ?> itemConfig = configuredItems.get(index);
            int slot = integer(itemConfig.get("slot"), "items[" + index + "].slot");
            if (slot < 0 || slot > 35 || items.containsKey(slot)) {
                throw new IllegalArgumentException("items[" + index + "].slot must be unique and between 0 and 35");
            }
            items.put(slot, createItem(itemConfig, "items[" + index + "]"));
        }

        ItemStack[] armor = new ItemStack[4];
        ConfigurationSection armorSection = section.getConfigurationSection("armor");
        if (armorSection != null) {
            for (int index = 0; index < ARMOR_KEYS.length; index++) {
                String materialName = armorSection.getString(ARMOR_KEYS[index]);
                if (materialName != null) {
                    Material material = material(materialName, "armor." + ARMOR_KEYS[index]);
                    armor[index] = new ItemStack(material);
                }
            }
        }

        ItemStack offhand = null;
        ConfigurationSection offhandSection = section.getConfigurationSection("offhand");
        if (offhandSection != null) {
            offhand = createItem(offhandSection.getValues(false), "offhand");
        }

        List<PotionEffect> effects = new ArrayList<>();
        for (Map<?, ?> effectConfig : section.getMapList("effects")) {
            Object rawType = effectConfig.get("type");
            if (!(rawType instanceof String effectName)) {
                throw new IllegalArgumentException("effects contains an entry without a string type");
            }
            NamespacedKey key = NamespacedKey.fromString(effectName.toLowerCase(Locale.ROOT));
            PotionEffectType type = key == null
                    ? null
                    : RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT).get(key);
            if (type == null) {
                throw new IllegalArgumentException("unknown potion effect: " + effectName);
            }
            Object rawDuration = effectConfig.containsKey("duration-seconds")
                    ? effectConfig.get("duration-seconds")
                    : 30;
            Object rawAmplifier = effectConfig.containsKey("amplifier")
                    ? effectConfig.get("amplifier")
                    : 0;
            int durationSeconds = integer(rawDuration, "effects.duration-seconds");
            int amplifier = integer(rawAmplifier, "effects.amplifier");
            if (durationSeconds <= 0 || durationSeconds > Integer.MAX_VALUE / 20 || amplifier < 0) {
                throw new IllegalArgumentException("effect duration must be positive and amplifier non-negative");
            }
            effects.add(new PotionEffect(type, durationSeconds * 20, amplifier,
                    false, true, true));
        }

        return new KitDefinition(normalizeId(id), enabled, Set.copyOf(modes), items, armor, offhand,
                List.copyOf(effects), health, food, saturation);
    }

    private ItemStack createItem(Map<?, ?> config, String path) {
        Object rawMaterial = config.get("material");
        if (!(rawMaterial instanceof String materialName)) {
            throw new IllegalArgumentException(path + ".material must be a material name");
        }
        Material material = material(materialName, path + ".material");
        int amount = config.containsKey("amount")
                ? integer(config.get("amount"), path + ".amount")
                : 1;
        if (amount < 1 || amount > material.getMaxStackSize()) {
            throw new IllegalArgumentException(path + ".amount is outside the material stack limit");
        }

        ItemStack item = new ItemStack(material, amount);
        Object rawPotion = config.get("potion");
        if (rawPotion != null) {
            if (!(item.getItemMeta() instanceof PotionMeta potionMeta) || !(rawPotion instanceof String potionName)) {
                throw new IllegalArgumentException(path + ".potion is only valid on potion items");
            }
            try {
                potionMeta.setBasePotionType(PotionType.valueOf(potionName.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException(path + ".potion is not a valid PotionType", exception);
            }
            item.setItemMeta(potionMeta);
        }

        Object rawEnchantments = config.get("enchantments");
        if (rawEnchantments instanceof Map<?, ?> enchantments) {
            for (Map.Entry<?, ?> entry : enchantments.entrySet()) {
                if (!(entry.getKey() instanceof String enchantmentName)) {
                    throw new IllegalArgumentException(path + ".enchantments contains an invalid key");
                }
                NamespacedKey key = NamespacedKey.fromString(enchantmentName.toLowerCase(Locale.ROOT));
                Enchantment enchantment = key == null
                        ? null
                        : RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT).get(key);
                if (enchantment == null) {
                    throw new IllegalArgumentException(path + ".enchantments references unknown enchantment "
                            + enchantmentName);
                }
                int level = integer(entry.getValue(), path + ".enchantments." + enchantmentName);
                if (level < 1 || level > enchantment.getMaxLevel() || !enchantment.canEnchantItem(item)) {
                    throw new IllegalArgumentException(path + " has invalid enchantment "
                            + enchantmentName + " level " + level);
                }
                item.addEnchantment(enchantment, level);
            }
        } else if (rawEnchantments != null) {
            throw new IllegalArgumentException(path + ".enchantments must be a map");
        }
        return item;
    }

    private Material material(String value, String path) {
        Material material = Material.matchMaterial(value);
        if (material == null || !material.isItem()) {
            throw new IllegalArgumentException(path + " is not an item material: " + value);
        }
        return material;
    }

    private int integer(Object value, String path) {
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(path + " must be an integer");
        }
        double numericValue = number.doubleValue();
        int integerValue = number.intValue();
        if (!Double.isFinite(numericValue) || numericValue != integerValue) {
            throw new IllegalArgumentException(path + " must be an integer");
        }
        return integerValue;
    }

    private String normalizeId(String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }

    public static final class KitDefinition {
        private final String id;
        private final boolean enabled;
        private final Set<String> compatibleModes;
        private final Map<Integer, ItemStack> items;
        private final ItemStack[] armor;
        private final ItemStack offhand;
        private final List<PotionEffect> effects;
        private final double health;
        private final int food;
        private final float saturation;

        private KitDefinition(
                String id,
                boolean enabled,
                Set<String> compatibleModes,
                Map<Integer, ItemStack> items,
                ItemStack[] armor,
                ItemStack offhand,
                List<PotionEffect> effects,
                double health,
                int food,
                float saturation
        ) {
            this.id = id;
            this.enabled = enabled;
            this.compatibleModes = compatibleModes;
            this.items = new HashMap<>();
            items.forEach((slot, item) -> this.items.put(slot, item.clone()));
            this.armor = cloneItems(armor);
            this.offhand = offhand == null ? null : offhand.clone();
            this.effects = effects;
            this.health = health;
            this.food = food;
            this.saturation = saturation;
        }

        public String id() {
            return id;
        }

        public boolean enabled() {
            return enabled;
        }

        public Set<String> compatibleModes() {
            return compatibleModes;
        }

        public Map<Integer, ItemStack> items() {
            Map<Integer, ItemStack> copy = new HashMap<>();
            items.forEach((slot, item) -> copy.put(slot, item.clone()));
            return Map.copyOf(copy);
        }

        public ItemStack[] armor() {
            return cloneItems(armor);
        }

        public ItemStack offhand() {
            return offhand == null ? null : offhand.clone();
        }

        public List<PotionEffect> effects() {
            return effects;
        }

        public double health() {
            return health;
        }

        public int food() {
            return food;
        }

        public float saturation() {
            return saturation;
        }
    }

    private static ItemStack[] cloneItems(ItemStack[] items) {
        ItemStack[] copy = new ItemStack[items.length];
        for (int i = 0; i < items.length; i++) {
            copy[i] = items[i] == null ? null : items[i].clone();
        }
        return copy;
    }
}
