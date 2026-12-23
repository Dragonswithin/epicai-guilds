package ai.epic.guilds.service;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStatus;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.util.TimeFormatter;
import io.papermc.paper.scoreboard.numbers.NumberFormat;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.scheduler.BukkitTask;

/**
 * The Assignment Sidebar: a scoreboard per player that lists the player's rank and the Assignments
 * still to be turned in. {@link GuildService} decides who sees it and with what data; this class
 * draws it, repeats {@link GuildService#refreshTaskScoreboards} on the configured interval, and
 * gives back the scoreboard a player had before when the sidebar goes away. Server thread only.
 */
public final class TaskScoreboardService {
    private static final String OBJECTIVE_NAME = "guild_tasks";
    private static final int MAX_LINES = 15;
    private static final int MAX_TEXT_LENGTH = 38;

    private final JavaPlugin plugin;
    private final Clock clock;
    private final Map<UUID, Scoreboard> managedScoreboards = new HashMap<>();
    private final Map<UUID, Scoreboard> previousScoreboards = new HashMap<>();
    private BukkitTask refreshTask;
    private GuildCatalog catalog;

    public TaskScoreboardService(JavaPlugin plugin, Clock clock) {
        this.plugin = plugin;
        this.clock = clock;
    }

    public void setCatalog(GuildCatalog catalog) {
        this.catalog = catalog;
    }

    public void start(GuildService guildService) {
        stop();
        if (catalog == null || !catalog.taskScoreboardEnabled()) {
            clearAll();
            return;
        }
        long periodTicks = Math.max(20L, catalog.taskScoreboardRefresh().toSeconds() * 20L);
        refreshTask = Bukkit.getScheduler().runTaskTimer(plugin, guildService::refreshTaskScoreboards, 40L, periodTicks);
    }

    public void stop() {
        if (refreshTask != null) {
            refreshTask.cancel();
            refreshTask = null;
        }
        clearAll();
    }

    public void updatePlayer(Player player, GuildDefinition guild, PlayerGuildState state, List<ActiveAssignment> assignments) {
        if (!player.isOnline()) {
            forgetPlayer(player.getUniqueId());
            return;
        }
        if (catalog == null || !catalog.taskScoreboardEnabled()) {
            clearPlayer(player);
            return;
        }
        Scoreboard scoreboard = scoreboardFor(player);
        if (scoreboard == null) {
            return;
        }
        Objective objective = objective(scoreboard);
        clearScoreboard(scoreboard);
        List<Component> lines = lines(guild, state, assignments);
        int score = lines.size();
        for (int i = 0; i < lines.size(); i++) {
            Score line = objective.getScore(entry(i));
            line.customName(lines.get(i));
            line.numberFormat(NumberFormat.blank());
            line.setScore(score--);
        }
        if (player.getScoreboard() != scoreboard) {
            previousScoreboards.put(player.getUniqueId(), player.getScoreboard());
            player.setScoreboard(scoreboard);
        }
    }

    public void clearPlayer(Player player) {
        if (!player.isOnline()) {
            forgetPlayer(player.getUniqueId());
            return;
        }
        UUID playerUuid = player.getUniqueId();
        Scoreboard managed = managedScoreboards.remove(playerUuid);
        Scoreboard previous = previousScoreboards.remove(playerUuid);
        if (managed != null && player.getScoreboard() == managed) {
            Scoreboard restore = previous == null ? mainScoreboard() : previous;
            if (restore != null) {
                player.setScoreboard(restore);
            }
        }
    }

    public void forgetPlayer(UUID playerUuid) {
        managedScoreboards.remove(playerUuid);
        previousScoreboards.remove(playerUuid);
    }

    private Scoreboard scoreboardFor(Player player) {
        Scoreboard scoreboard = managedScoreboards.get(player.getUniqueId());
        if (scoreboard != null) {
            return scoreboard;
        }
        ScoreboardManager manager = Bukkit.getScoreboardManager();
        if (manager == null) {
            return null;
        }
        scoreboard = manager.getNewScoreboard();
        managedScoreboards.put(player.getUniqueId(), scoreboard);
        return scoreboard;
    }

    private Objective objective(Scoreboard scoreboard) {
        Objective objective = scoreboard.getObjective(OBJECTIVE_NAME);
        if (objective == null) {
            objective = scoreboard.registerNewObjective(
                    OBJECTIVE_NAME,
                    Criteria.DUMMY,
                    Component.text("Guild Tasks", NamedTextColor.GOLD)
            );
            objective.setDisplaySlot(DisplaySlot.SIDEBAR);
            objective.numberFormat(NumberFormat.blank());
        }
        return objective;
    }

    private void clearScoreboard(Scoreboard scoreboard) {
        for (String entry : new ArrayList<>(scoreboard.getEntries())) {
            scoreboard.resetScores(entry);
        }
    }

    private List<Component> lines(GuildDefinition guild, PlayerGuildState state, List<ActiveAssignment> assignments) {
        Instant now = Instant.now(clock);
        List<Component> lines = new ArrayList<>();
        lines.add(text(GuildLevelText.guildRank(guild, state.level()), NamedTextColor.GOLD));

        List<ActiveAssignment> visible = assignments.stream()
                .filter(assignment -> !assignment.turnedIn())
                .sorted(Comparator.comparing(ActiveAssignment::expiresAt).thenComparing(ActiveAssignment::id))
                .toList();
        if (visible.isEmpty()) {
            lines.add(text("No active assignments", NamedTextColor.YELLOW));
            return lines;
        }

        for (ActiveAssignment assignment : visible) {
            if (lines.size() >= MAX_LINES - 1) {
                break;
            }
            lines.add(text(shorten(assignment.description()), NamedTextColor.WHITE));
            lines.add(statusLine(assignment, now));
        }
        return lines.size() > MAX_LINES ? lines.subList(0, MAX_LINES) : lines;
    }

    private Component statusLine(ActiveAssignment assignment, Instant now) {
        AssignmentStatus status = AssignmentStatus.of(assignment, now);
        if (status == AssignmentStatus.EXPIRED) {
            return text(status.label(), NamedTextColor.RED);
        }
        Duration remaining = Duration.between(now, assignment.expiresAt());
        if (status == AssignmentStatus.READY) {
            return text(status.label() + " - " + TimeFormatter.concise(remaining), NamedTextColor.GREEN);
        }
        int left = Math.max(0, assignment.goal() - assignment.progress());
        return text(left + " left - " + TimeFormatter.concise(remaining), NamedTextColor.GRAY);
    }

    private Component text(String value, NamedTextColor color) {
        return Component.text(shorten(value), color);
    }

    private String shorten(String value) {
        if (value.length() <= MAX_TEXT_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_TEXT_LENGTH - 3) + "...";
    }

    private String entry(int index) {
        return "guild_task_line_" + index;
    }

    private Scoreboard mainScoreboard() {
        ScoreboardManager manager = Bukkit.getScoreboardManager();
        return manager == null ? null : manager.getMainScoreboard();
    }

    private void clearAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            clearPlayer(player);
        }
        managedScoreboards.clear();
        previousScoreboards.clear();
    }
}
