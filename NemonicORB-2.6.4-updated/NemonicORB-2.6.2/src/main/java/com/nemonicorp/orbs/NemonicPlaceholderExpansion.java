package com.nemonicorp.orbs;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Method;

/**
 * Registra placeholders do NemonicRP no PlaceholderAPI para uso no MythicHUD.
 *
 *   %nemonicorp_mana%         → mana atual
 *   %nemonicorp_mana_max%     → mana máxima
 *   %nemonicorp_mana_pct%     → % de mana (0–100)
 *   %nemonicorp_energy%       → energia secundária
 *   %nemonicorp_energy_max%   → máximo energia
 *   %nemonicorp_energy_pct%   → % energia (0–100)
 *   %nemonicorp_level%        → nível de classe
 *   %nemonicorp_season%       → estação do ano
 *   %nemonicorp_temperature%  → temperatura °C
 */
public class NemonicPlaceholderExpansion extends PlaceholderExpansion {

    private final NemonicOrbPlugin plugin;

    // Reflection cache MMOCore
    private Class<?> pdClass;
    private Method   pdGet;
    private Method   pdGetLevel;
    private Method   pdGetMana;
    private Method   pdGetMaxMana;
    private boolean  mmoResolved = false;

    public NemonicPlaceholderExpansion(NemonicOrbPlugin plugin) {
        this.plugin = plugin;
    }

    @Override public @NotNull String getIdentifier() { return "nemonicorp"; }
    @Override public @NotNull String getAuthor()     { return "NemonicRP"; }
    @Override public @NotNull String getVersion()    { return plugin.getDescription().getVersion(); }
    @Override public boolean persist()               { return true; }
    @Override public boolean canRegister()           { return true; }

    @Override
    public String onPlaceholderRequest(Player player, @NotNull String params) {
        if (player == null) return "";
        return switch (params) {
            case "mana"        -> String.format("%.0f", getMana(player));
            case "mana_max"    -> String.format("%.0f", getMaxMana(player));
            case "mana_pct"    -> String.valueOf((int)(getMana(player) / getMaxMana(player) * 100));
            case "energy"      -> String.format("%.0f", getSecondaryEnergy(player));
            case "energy_max"  -> String.format("%.0f", getMaxSecondaryEnergy(player));
            case "energy_pct"  -> String.valueOf((int)(getSecondaryEnergy(player) / getMaxSecondaryEnergy(player) * 100));
            case "level"       -> String.valueOf(getClassLevel(player));
            case "season"      -> getSeason(player);
            case "temperature" -> String.format("%.0f", getBiomeTemp(player));
            default            -> null;
        };
    }

    // ── Dados ─────────────────────────────────────────────────────────────────

    private double getBiomeTemp(Player player) {
        try {
            double raw   = player.getLocation().getBlock().getTemperature();
            double scale = plugin.getConfig().getDouble("hud.temperature-scale", 1.0);
            return Math.round((raw * 35.0 - 10.0) * scale * 10.0) / 10.0;
        } catch (Exception e) { return 15.0; }
    }

    private String getSeason(Player player) {
        String override = plugin.getConfig().getString("hud.season-override", "");
        if (override != null && !override.isBlank()) return override;
        String biome = player.getLocation().getBlock().getBiome().getKey().getKey().toLowerCase();
        if (biome.contains("snowy") || biome.contains("frozen") || biome.contains("ice"))        return "Inverno";
        if (biome.contains("desert") || biome.contains("badlands") || biome.contains("savanna")) return "Verão";
        if (biome.contains("jungle") || biome.contains("swamp") || biome.contains("mushroom"))   return "Primavera";
        long day = player.getWorld().getFullTime() / 24000L;
        return switch ((int)(day % 4)) {
            case 0 -> "Primavera"; case 1 -> "Verão"; case 2 -> "Outono"; default -> "Inverno";
        };
    }

    // ── MMOCore via reflection ─────────────────────────────────────────────────

    private boolean resolveMMO() {
        if (mmoResolved) return pdClass != null;
        mmoResolved = true;
        if (!org.bukkit.Bukkit.getPluginManager().isPluginEnabled("MMOCore")) return false;
        try {
            pdClass      = Class.forName("net.Indyuce.mmocore.api.player.PlayerData");
            pdGet        = pdClass.getMethod("get", Player.class);
            pdGetLevel   = pdClass.getMethod("getLevel");
            pdGetMana    = pdClass.getMethod("getMana");
            pdGetMaxMana = pdClass.getMethod("getMaxMana");
            return true;
        } catch (Exception e) { pdClass = null; return false; }
    }

    private Object getPlayerData(Player player) {
        if (!resolveMMO()) return null;
        try { return pdGet.invoke(null, player); } catch (Exception e) { return null; }
    }

    private int getClassLevel(Player player) {
        Object d = getPlayerData(player);
        if (d != null) try { return (int) pdGetLevel.invoke(d); } catch (Exception ignored) {}
        return player.getLevel();
    }

    private double getMana(Player player) {
        Object d = getPlayerData(player);
        if (d != null) try { return ((Number) pdGetMana.invoke(d)).doubleValue(); } catch (Exception ignored) {}
        return player.getFoodLevel() * 50.0;
    }

    private double getMaxMana(Player player) {
        Object d = getPlayerData(player);
        if (d != null) try { return Math.max(1.0, ((Number) pdGetMaxMana.invoke(d)).doubleValue()); } catch (Exception ignored) {}
        return 1000.0;
    }

    private double getSecondaryEnergy(Player player) { return Math.max(0, player.getAbsorptionAmount()); }
    private double getMaxSecondaryEnergy(Player player) { return plugin.getConfig().getDouble("hud.max-secondary-energy", 10000.0); }
}
