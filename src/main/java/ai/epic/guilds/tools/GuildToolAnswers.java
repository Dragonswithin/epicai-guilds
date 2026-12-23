package ai.epic.guilds.tools;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStatus;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.BuffType;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.domain.Leveling;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.service.AssignmentIssueRules;
import ai.epic.guilds.service.GuildLevelText;
import ai.epic.guilds.service.GuildsCoreContract;
import ai.epic.guilds.service.LeaderStanding;
import ai.epic.guilds.service.PlayerStanding;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Puts what {@link GuildTools} has read, and the state that a change replaces, into answers: plain
 * maps in the words that players see, with units in the names, UTC times and stable IDs beside
 * display names. Pure. It decides nothing: states, ranks, progress and unlocks come from the
 * same {@code domain} and {@code service} types that the menus and commands use.
 */
final class GuildToolAnswers {
    private GuildToolAnswers() {
    }

    /** One page of a list, with how many there are in all and where the next page starts. */
    static <T> Map<String, Object> page(List<T> all, ToolCatalog.Input input, String name,
            Function<T, Map<String, Object>> row) {
        int from = Math.min(input.integer("offset"), all.size());
        int to = Math.min(from + input.integer("limit"), all.size());
        Map<String, Object> page = ToolJson.object("total", all.size(), name, all.subList(from, to).stream().map(row).toList());
        if (to < all.size()) {
            page.put("nextOffset", to);
        }
        return page;
    }

    static Map<String, Object> core(GuildsCoreContract.Finding core) {
        Map<String, Object> answer = ToolJson.object(
                "foundApi", core.version(),
                "requiredApi", GuildsCoreContract.requiredVersions(),
                "usable", core.failure() == null);
        if (core.failure() != null) {
            answer.put("problem", core.failure());
        }
        return answer;
    }

    /** The word for a leader's state; a guild without a leader record has {@code none}. */
    static String leaderState(LeaderStanding leader) {
        return leader == null ? "none" : leader.presence().name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    static Map<String, Object> leader(GuildDefinition guild, LeaderStanding leader) {
        Map<String, Object> answer = ToolJson.object("state", leaderState(leader));
        if (leader != null) {
            answer.put("id", leader.record().id());
        }
        String note = leaderNote(guild, leader);
        if (note != null) {
            answer.put("note", note);
        }
        return answer;
    }

    /** As {@link #leader}, with where the operator placed the leader. */
    static Map<String, Object> placedLeader(GuildDefinition guild, LeaderStanding leader) {
        Map<String, Object> answer = leader(guild, leader);
        if (leader != null) {
            LeaderRecord record = leader.record();
            answer.put("world", record.worldName());
            answer.put("x", Math.round(record.x()));
            answer.put("y", Math.round(record.y()));
            answer.put("z", Math.round(record.z()));
            answer.put("placedAt", time(record.createdAt()));
        }
        return answer;
    }

    /** What is wrong with a leader and what helps, or null when it works. */
    private static String leaderNote(GuildDefinition guild, LeaderStanding leader) {
        if (leader == null) {
            return "The guild has no leader, so players cannot join it or turn Assignments in. An operator places one "
                    + "in the game with /epicaiguilds leader spawn " + guild.id() + ".";
        }
        return switch (leader.presence()) {
            case PRESENT, AWAY -> leader.takenUp() ? null
                    : "Guilds has not taken this leader up since the last start or reload, so using it does nothing. "
                            + "The server log says why. /epicaiguilds reload tries again.";
            case NEEDS_REVIEW -> "EpicAI-Core holds this leader back until an operator reviews it.";
            case NOT_REGISTERED -> "EpicAI-Core has no such leader: the world " + leader.record().worldName()
                    + " is not loaded, or restoring the leader failed. The server log says which. "
                    + "/epicaiguilds reload tries again.";
            case UNKNOWN -> "EpicAI-Core did not say how the leader stands. The server log has the details.";
        };
    }

    static List<Map<String, Object>> joinCost(GuildDefinition guild) {
        return guild.joinRequirements().stream()
                .map(requirement -> ToolJson.object("amount", requirement.amount(), "of", requirement.label()))
                .toList();
    }

    /** What each Guild Level itself adds, as the Guild Progression screen shows it. */
    static List<Map<String, Object>> levels(GuildDefinition guild) {
        return guild.levelThresholds().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> level(guild, entry.getKey(), entry.getValue()))
                .toList();
    }

    private static Map<String, Object> level(GuildDefinition guild, int level, int startsAt) {
        return ToolJson.object(
                "guildLevel", level,
                "rank", GuildLevelText.guildRank(guild, level),
                "startsAtGuildXp", startsAt,
                "kits", guild.kitsByLevel().stream()
                        .filter(kit -> kit.requiredLevel() == level)
                        .map(kit -> ToolJson.object("id", kit.id(), "name", kit.name(),
                                "cooldownHours", kit.cooldown().toHours()))
                        .toList(),
                "boosts", guild.buffsAtLevel(level, BuffType.POTION).stream().map(GuildLevelText::boostSummary).toList(),
                "passivePerks", guild.buffsAtLevel(level, BuffType.EVENT).stream()
                        .map(GuildLevelText::passivePerkSummary).toList(),
                "newAssignments", guild.tasks().stream().filter(task -> task.minLevel() == level).count());
    }

    /** A member in a list. */
    static Map<String, Object> member(GuildDefinition guild, PlayerGuildState state, boolean online) {
        return ToolJson.object(
                "uuid", state.playerUuid().toString(),
                "name", state.playerName(),
                "online", online,
                "guildLevel", state.level(),
                "rank", GuildLevelText.guildRank(guild, state.level()),
                "guildXp", state.xp(),
                "joinedAt", time(state.joinedAt()));
    }

    static Map<String, Object> progress(GuildDefinition guild, PlayerGuildState state) {
        Leveling.Progress progress = Leveling.progress(guild.levelThresholds(), state.xp(), state.level());
        return ToolJson.object(
                "maxGuildLevelReached", progress.maxLevelReached(),
                "guildXpIntoLevel", progress.xpIntoLevel(),
                "guildXpInLevel", progress.levelSpanXp(),
                "guildXpToNextLevel", progress.xpToNextLevel());
    }

    /** The current Assignment set, or null when the player has none. */
    static Map<String, Object> assignmentSet(List<ActiveAssignment> assignments, Instant now) {
        if (assignments.isEmpty()) {
            return null;
        }
        Instant issued = assignments.stream().map(ActiveAssignment::issuedAt).min(Comparator.naturalOrder()).orElseThrow();
        Instant ends = assignments.stream().map(ActiveAssignment::expiresAt).max(Comparator.naturalOrder()).orElseThrow();
        return ToolJson.object(
                "issuedAt", time(issued),
                "expiresAt", time(ends),
                "secondsLeft", Math.max(0L, Duration.between(now, ends).toSeconds()),
                "readyToTurnIn", assignments.stream()
                        .filter(assignment -> AssignmentStatus.of(assignment, now) == AssignmentStatus.READY)
                        .count(),
                "assignments", assignments.stream()
                        .map(assignment -> ToolJson.object(
                                "id", assignment.taskId(),
                                "description", assignment.description(),
                                "state", AssignmentStatus.of(assignment, now).label(),
                                "progress", assignment.progress(),
                                "goal", assignment.goal(),
                                "guildXp", assignment.xp()))
                        .toList());
    }

    /** What a set holds as it is stored, for a plan: without the time left and what follows from it. */
    static List<Map<String, Object>> storedAssignments(List<ActiveAssignment> assignments) {
        return assignments.stream()
                .map(assignment -> ToolJson.object("id", assignment.taskId(), "progress", assignment.progress(),
                        "goal", assignment.goal(), "turnedIn", assignment.turnedIn()))
                .toList();
    }

    /** When the plugin gives the next Assignment set to a player who is due one. */
    static String whenASetComes(GuildCatalog catalog, PlayerStanding standing) {
        String byLeader = "when the player uses the leader of their guild";
        if (!catalog.taskScoreboardEnabled()) {
            return "It comes " + byLeader + ".";
        }
        String bySidebar = "by itself within " + catalog.taskScoreboardRefresh().toSeconds() + " seconds";
        if (!standing.loaded()) {
            return "It comes " + bySidebar + " while the player has the Assignment Sidebar on, and otherwise " + byLeader + ".";
        }
        return standing.sidebarShown()
                ? "The player has the Assignment Sidebar on, so it comes " + bySidebar + "."
                : "The player has the Assignment Sidebar off, so it comes " + byLeader + ".";
    }

    /** When each Kit was last claimed, by Kit ID. */
    static Map<String, Object> kitsClaimedAt(Map<String, Instant> claims) {
        Map<String, Object> answer = new TreeMap<>();
        claims.forEach((kit, claimed) -> answer.put(kit, time(claimed)));
        return answer;
    }

    static Map<String, Object> streak(AssignmentStreak streak, int maxDays) {
        return ToolJson.object(
                "days", streak.streakDays(),
                "maxDays", maxDays,
                "lastCompletedOn", streak.lastCompletionDate() == null ? null : streak.lastCompletionDate().toString());
    }

    static Map<String, Object> rule(AssignmentIssueRules.Rule rule) {
        Map<String, Object> answer = ToolJson.object(
                "name", rule.name(),
                "verdict", rule.verdict().name().toLowerCase(Locale.ROOT),
                "saw", rule.saw());
        if (rule.satisfiedBy() != null) {
            answer.put("satisfiedBy", rule.satisfiedBy());
        }
        return answer;
    }

    static String time(Instant instant) {
        return instant == null ? null : instant.toString();
    }
}
