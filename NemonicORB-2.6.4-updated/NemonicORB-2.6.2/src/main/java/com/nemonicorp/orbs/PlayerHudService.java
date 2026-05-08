package com.nemonicorp.orbs;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.*;

import java.lang.reflect.Method;
import java.util.*;

/**
 * HUD via Scoreboard Sidebar — canto superior direito, sem scores visíveis.
 *
 * Linhas (topo → baixo):
 *   ☀ Outono
 *   🌡 12 °C
 *   ✦ 5
 *   0.0 / 10000.0
 *   ⚡ 1000.0 / 1000.0
 *
 * Compatível com Paper/Spigot 1.20+
 */
public class PlayerHudService implements Listener {

    private static final String OBJ_NAME = "nemoHud";

    // Score maior = linha mais alta na tela
    private static final int SCORE_SEASON = 5;
    private static final int SCORE_TEMP   = 4;
    private static final int SCORE_LEVEL  = 3;
    private static final int SCORE_ENERGY = 2;
    private static final int SCORE_MANA   = 1;

    // Placeholders únicos por linha — o texto visível vai no Team.prefix
    // O placeholder em si fica invisível (código de cor vazio)
    private static final String[] PLACEHOLDERS = {
            "§0§r", "§1§r", "§2§r", "§3§r", "§4§r"
    };

    private static final int IDX_SEASON = 0;
    private static final int IDX_TEMP   = 1;
    private static final int IDX_LEVEL  = 2;
    private static final int IDX_ENERGY = 3;
    private static final int IDX_MANA   = 4;

    private final NemonicOrbPlugin plugin;
    private BukkitTask task;
    private final Map<UUID, Scoreboard> playerBoards = new HashMap<>();

    // Reflection MMOCore — resolvido uma vez, reutilizado sempre
    private Class<?> pdClass;
    private Method   pdGet, pdGetLevel, pdGetMana, pdGetMaxMana;
    private boolean  mmoResolved = false;

    public PlayerHudService(NemonicOrbPlugin plugin) {
        this.plugin = plugin;
    }

    // ── Ciclo de vida ──────────────────────────────────────────────────────────

    public boolean isEnabled() {
        return plugin.getConfig().getBoolean("hud.enabled", true);
    }

    public void start() {
        if (!isEnabled()) return;
        long ticks = plugin.getConfig().getLong("hud.update-ticks", 20L);
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tickAll, ticks, ticks);
        plugin.getLogger().info("[HUD] Iniciado (intervalo: " + ticks + " ticks).");
    }

    public void stop() {
        if (task != null) { task.cancel(); task = null; }
        playerBoards.forEach((id, board) -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.setScoreboard(
                    Bukkit.getScoreboardManager().getMainScoreboard());
        });
        playerBoards.clear();
        plugin.getLogger().info("[HUD] Encerrado.");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        removeBoard(e.getPlayer());
    }

    // ── Tick ───────────────────────────────────────────────────────────────────

    private void tickAll() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            try { updateHud(p); }
            catch (Exception ex) {
                if (plugin.getConfig().getBoolean("debug", false))
                    plugin.getLogger().warning("[HUD] Erro em " + p.getName() + ": " + ex.getMessage());
            }
        }
    }

    // ── HUD ────────────────────────────────────────────────────────────────────

    private void updateHud(Player player) {
        Scoreboard board = playerBoards.computeIfAbsent(
                player.getUniqueId(), id -> createBoard(player));

        Objective obj = board.getObjective(OBJ_NAME);
        if (obj == null) {
            // Board corrompido — recriar
            playerBoards.remove(player.getUniqueId());
            updateHud(player);
            return;
        }

        setLine(board, IDX_SEASON, buildSeason(player));
        setLine(board, IDX_TEMP,   buildTemp(player));
        setLine(board, IDX_LEVEL,  buildLevel(player));
        setLine(board, IDX_ENERGY, buildEnergy(player));
        setLine(board, IDX_MANA,   buildMana(player));

        player.setScoreboard(board);
    }

    /**
     * Atualiza o texto visível de uma linha via Team.prefix.
     * O score (número) é escondido colocando o número como "§r" (reset invisível)
     * dentro do suffix — mas a técnica mais robusta é setar o prefix com o texto
     * e deixar o entry (placeholder) como string vazia de cor.
     */
    private void setLine(Scoreboard board, int idx, String text) {
        Team team = board.getTeam("hud_" + idx);
        if (team != null) team.setPrefix(text);
    }

    private Scoreboard createBoard(Player player) {
        Scoreboard board = Bukkit.getScoreboardManager().getNewScoreboard();

        Objective obj = board.registerNewObjective(
                OBJ_NAME,
                "dummy",
                // Título vazio — §k = texto ofuscado invisível de 1 char
                // Usamos espaço com cor preta para sumir na maioria dos UIs
                "§0 "
        );
        obj.setDisplaySlot(DisplaySlot.SIDEBAR);

        // Tenta esconder os números via reflection (Paper 1.20.4+)
        tryHideNumbers(obj);

        int[] scores = {SCORE_SEASON, SCORE_TEMP, SCORE_LEVEL, SCORE_ENERGY, SCORE_MANA};

        for (int i = 0; i < PLACEHOLDERS.length; i++) {
            Team team = board.registerNewTeam("hud_" + i);
            team.addEntry(PLACEHOLDERS[i]);
            team.setPrefix("");   // preenchido no updateHud
            team.setSuffix("");

            Score score = obj.getScore(PLACEHOLDERS[i]);
            score.setScore(scores[i]);

            // Tenta esconder o número individual via reflection
            tryHideScore(score);
        }

        player.setScoreboard(board);
        return board;
    }

    /**
     * Esconde os números do Objective inteiro via reflection.
     * Funciona no Paper 1.20.4+ (método numberFormat).
     * Falha silenciosamente em versões mais antigas.
     */
    private void tryHideNumbers(Objective obj) {
        try {
            // net.kyori.adventure.text.format.Style estático "empty"
            Class<?> blankFmt = Class.forName(
                    "net.kyori.adventure.text.format.Style");
            Object blank = blankFmt.getMethod("empty").invoke(null);

            // Objective#numberFormat(net.kyori.adventure.text.format.Style)
            // Na verdade o método recebe NumberFormat — tentamos BlankFormat
            Class<?> blankFormatClass = Class.forName(
                    "io.papermc.paper.scoreboard.numbers.BlankFormat");
            Object blankInstance = blankFormatClass.getField("INSTANCE").get(null);

            Method nf = obj.getClass().getMethod("numberFormat",
                    Class.forName("io.papermc.paper.scoreboard.numbers.NumberFormat"));
            nf.invoke(obj, blankInstance);
        } catch (Exception ignored) {
            // Versão não suporta — números ficam visíveis mas o HUD ainda funciona
        }
    }

    /**
     * Esconde o número de um Score individual via reflection.
     */
    private void tryHideScore(Score score) {
        try {
            Class<?> blankFormatClass = Class.forName(
                    "io.papermc.paper.scoreboard.numbers.BlankFormat");
            Object blankInstance = blankFormatClass.getField("INSTANCE").get(null);

            Method nf = score.getClass().getMethod("numberFormat",
                    Class.forName("io.papermc.paper.scoreboard.numbers.NumberFormat"));
            nf.invoke(score, blankInstance);
        } catch (Exception ignored) {}
    }

    public void removeBoard(Player player) {
        playerBoards.remove(player.getUniqueId());
        if (player.isOnline())
            player.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
    }

    // ── Builders de linha ──────────────────────────────────────────────────────

    private String buildSeason(Player player) {
        String icon = isDay(player) ? "§6☀" : "§e\uD83C\uDF19";
        return icon + " §e" + getSeason(player);
    }

    private String buildTemp(Player player) {
        double tempC = getBiomeTemp(player);
        String color = tempC > 30 ? "§c" : tempC < 5 ? "§b" : "§f";
        return "§7\uD83C\uDF21 " + color + String.format("%.0f §7°C", tempC);
    }

    private String buildLevel(Player player) {
        return "§7✦ §a" + getClassLevel(player);
    }

    private String buildEnergy(Player player) {
        double e  = getSecondaryEnergy(player);
        double me = getMaxSecondaryEnergy(player);
        return String.format("§f%.1f §7/ §f%.1f", e, me);
    }

    private String buildMana(Player player) {
        double m  = getMana(player);
        double mm = getMaxMana(player);
        return String.format("§b⚡ §9%.1f §7/ §9%.1f", m, mm);
    }

    // ── Dados de mundo ─────────────────────────────────────────────────────────

    private boolean isDay(Player player) {
        long t = player.getWorld().getTime();
        return t < 12300 || t > 23850;
    }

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

        String biome = player.getLocation().getBlock()
                .getBiome().getKey().getKey().toLowerCase();
        if (biome.contains("snowy") || biome.contains("frozen") || biome.contains("ice"))
            return "Inverno";
        if (biome.contains("desert") || biome.contains("badlands") || biome.contains("savanna"))
            return "Verão";
        if (biome.contains("jungle") || biome.contains("swamp") || biome.contains("mushroom"))
            return "Primavera";

        long day = player.getWorld().getFullTime() / 24000L;
        return switch ((int) (day % 4)) {
            case 0 -> "Primavera";
            case 1 -> "Verão";
            case 2 -> "Outono";
            default -> "Inverno";
        };
    }

    // ── MMOCore via reflection ─────────────────────────────────────────────────

    private boolean resolveMMO() {
        if (mmoResolved) return pdClass != null;
        mmoResolved = true;
        if (!Bukkit.getPluginManager().isPluginEnabled("MMOCore")) return false;
        try {
            pdClass      = Class.forName("net.Indyuce.mmocore.api.player.PlayerData");
            pdGet        = pdClass.getMethod("get", Player.class);
            pdGetLevel   = pdClass.getMethod("getLevel");
            pdGetMana    = pdClass.getMethod("getMana");
            pdGetMaxMana = pdClass.getMethod("getMaxMana");
            plugin.getLogger().info("[HUD] MMOCore detectado.");
            return true;
        } catch (Exception e) {
            pdClass = null;
            plugin.getLogger().warning("[HUD] MMOCore incompatível: " + e.getMessage());
            return false;
        }
    }

    private Object getPlayerData(Player player) {
        if (!resolveMMO()) return null;
        try { return pdGet.invoke(null, player); }
        catch (Exception e) { return null; }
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

    private double getSecondaryEnergy(Player player) {
        return Math.max(0, player.getAbsorptionAmount());
    }

    private double getMaxSecondaryEnergy(Player player) {
        return plugin.getConfig().getDouble("hud.max-secondary-energy", 10000.0);
    }
}