package ai.epic.guilds.service;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentSelector;
import ai.epic.guilds.domain.AssignmentStatus;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.GuildRules;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.PlayerRecovery;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.util.TimeFormatter;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Explains whether a player gets a new Assignment set now: every rule that stands between the player
 * and a stored set, with the value it saw and what would satisfy it. Players do not pick
 * Assignments. The plugin draws a set when one is due and nothing holds the player back, and this
 * class reads the same facts without asking for one.
 *
 * <p>The rules are enforced where the change happens: {@link GuildRules#needsNewAssignments} decides
 * that a set is due and {@link AssignmentSelector#openAt} what it can be drawn from,
 * {@link GuildService} gives none when that is nothing ({@link NoOpenAssignment}) and refuses a player
 * whose data is not ready or whose recovery is paused, and
 * {@code GuildRepository.mutatePlayerState} refuses one with an open receipt. This is their
 * explanation and {@code AssignmentIssueRulesTest} holds the two together. Pure: it takes a
 * {@link PlayerStanding} and stored rows that were read elsewhere, and starts nothing.
 */
public final class AssignmentIssueRules {
    private AssignmentIssueRules() {
    }

    /** What a rule came to. */
    public enum Verdict {
        /** The rule lets a new set through. */
        PASSED,
        /** The rule holds a new set back. */
        FAILED,
        /** It cannot be told now, for example because it is decided when the player joins. */
        UNKNOWN
    }

    /**
     * One rule and how it stands.
     *
     * @param name a stable name
     * @param verdict what it came to
     * @param saw the value it looked at, in words
     * @param satisfiedBy what would satisfy it, or null when it passed
     */
    public record Rule(String name, Verdict verdict, String saw, String satisfiedBy) {
        private static Rule passed(String name, String saw) {
            return new Rule(name, Verdict.PASSED, saw, null);
        }

        private static Rule failed(String name, String saw, String satisfiedBy) {
            return new Rule(name, Verdict.FAILED, saw, satisfiedBy);
        }

        private static Rule unknown(String name, String saw, String satisfiedBy) {
            return new Rule(name, Verdict.UNKNOWN, saw, satisfiedBy);
        }
    }

    /**
     * Everything the rules look at.
     *
     * @param standing how the player stands in the running plugin
     * @param state the player's guild, Guild XP and Guild Level, live when loaded and stored otherwise
     * @param assignments the player's current set, from the same place as {@code state}
     * @param reserving the open receipt that reserves the player in storage, or null
     * @param catalog the loaded guild configuration
     * @param wanted one Assignment of the player's guild that was asked about, or null for any
     * @param now the time to judge at
     */
    public record Facts(
            PlayerStanding standing,
            PlayerGuildState state,
            List<ActiveAssignment> assignments,
            PlayerRecovery reserving,
            GuildCatalog catalog,
            TaskDefinition wanted,
            Instant now
    ) {
    }

    /**
     * Evaluates every rule, also past the first that fails.
     *
     * @param facts what to judge
     * @return the rules in a fixed order
     */
    public static List<Rule> evaluate(Facts facts) {
        List<Rule> rules = new ArrayList<>();
        PlayerStanding standing = facts.standing();
        rules.add(standing.online()
                ? Rule.passed("player_online", "online")
                : Rule.failed("player_online", "not online",
                        "The player joins the server. Assignments are given only to a connected player."));
        rules.add(dataLoaded(standing));
        rules.add(recoveryNotPaused(standing));
        rules.add(standing.reconnectRequired()
                ? Rule.failed("kit_package_settled", "a Kit package opened in this session has not settled",
                        "The player leaves the server and joins again.")
                : Rule.passed("kit_package_settled", "no Kit package is waiting"));
        rules.add(standing.changeInProgress()
                ? Rule.failed("no_other_change", "another guild change of this player is being saved",
                        "The change finishes, normally within a second.")
                : Rule.passed("no_other_change", "no other guild change is running"));
        rules.add(facts.reserving() == null
                ? Rule.passed("receipts_settled", "no open receipt")
                : Rule.failed("receipts_settled", "an open " + facts.reserving().label() + " receipt",
                        "Guilds settles the receipt when the action finishes, or when the player joins again."));
        GuildDefinition guild = facts.catalog().guild(facts.state().guildId()).orElse(null);
        rules.add(inAGuild(facts.state()));
        rules.add(guildConfigured(facts.state(), guild));
        List<TaskDefinition> open = guild == null
                ? List.of() : AssignmentSelector.openAt(guild.tasks(), facts.state().level());
        rules.add(currentSetEnded(facts, open));
        rules.add(assignmentOpen(facts, guild, open));
        return List.copyOf(rules);
    }

    private static Rule dataLoaded(PlayerStanding standing) {
        if (!standing.online()) {
            return Rule.unknown("guild_data_loaded", "loaded only while the player is online",
                    "The player joins the server.");
        }
        if (standing.recovering()) {
            return Rule.failed("guild_data_loaded", "still being loaded or recovered",
                    "Loading finishes, normally within a few seconds of joining.");
        }
        return standing.loaded()
                ? Rule.passed("guild_data_loaded", "loaded")
                : Rule.failed("guild_data_loaded", "not loaded",
                        "The player uses /guild or joins again, which loads it. The server log says why loading failed.");
    }

    private static Rule recoveryNotPaused(PlayerStanding standing) {
        String name = "recovery_not_paused";
        PlayerRecovery paused = standing.pausedRecovery();
        if (paused != null) {
            return Rule.failed(name, paused.reviewReason(),
                    "An administrator compares the player's items with the open " + paused.label()
                            + " receipt. Guilds checks again when the player joins, and pauses again while they disagree.");
        }
        PlayerRecovery mismatched = standing.mismatchedRecovery();
        if (mismatched != null) {
            return Rule.failed(name, "the " + mismatched.label() + " marker on the player does not match this session, "
                            + "so the player's next guild action pauses it",
                    "The player joins again. Guilds then compares the marker with its receipt.");
        }
        return standing.online()
                ? Rule.passed(name, "nothing is paused")
                : Rule.unknown(name, "decided when the player joins", "The player joins the server.");
    }

    private static Rule inAGuild(PlayerGuildState state) {
        return state.hasGuild()
                ? Rule.passed("in_a_guild", state.guildId())
                : Rule.failed("in_a_guild", "no guild",
                        "The player applies at a guildmaster and pays the join cost.");
    }

    private static Rule guildConfigured(PlayerGuildState state, GuildDefinition guild) {
        String name = "guild_configured";
        if (!state.hasGuild()) {
            return Rule.unknown(name, "no guild to look up", "The player joins a guild.");
        }
        return guild != null
                ? Rule.passed(name, guild.name() + " Guild")
                : Rule.failed(name, "config.yml defines no guild " + state.guildId(),
                        "The guild is added under guilds in config.yml again, or the player switches to another guild.");
    }

    private static Rule currentSetEnded(Facts facts, List<TaskDefinition> open) {
        String name = "current_set_ended";
        List<ActiveAssignment> assignments = facts.assignments();
        if (assignments.isEmpty()) {
            return Rule.passed(name, "no current Assignments");
        }
        if (GuildRules.needsNewAssignments(assignments, facts.now())) {
            return Rule.passed(name, "all " + assignments.size() + " Assignments of the last set have expired");
        }
        Instant ends = assignments.stream().map(ActiveAssignment::expiresAt).max(Comparator.naturalOrder()).orElseThrow();
        Map<String, Long> states = assignments.stream().collect(Collectors.groupingBy(
                assignment -> AssignmentStatus.of(assignment, facts.now()).label(),
                LinkedHashMap::new,
                Collectors.counting()));
        String counts = states.entrySet().stream()
                .map(entry -> entry.getValue() + " " + entry.getKey())
                .collect(Collectors.joining(", "));
        return Rule.failed(name, "a set of " + assignments.size() + " Assignments (" + counts + ") that runs until " + ends,
                "The set runs out in " + TimeFormatter.concise(Duration.between(facts.now(), ends))
                        + ". Turning everything in does not bring the next set earlier."
                        + (open.isEmpty() ? "" : " An administrator can replace it now with /epicaiguilds assignment reroll "
                                + facts.state().playerName() + "."));
    }

    private static Rule assignmentOpen(Facts facts, GuildDefinition guild, List<TaskDefinition> open) {
        String name = "assignment_open_at_level";
        if (guild == null) {
            return Rule.unknown(name, "no configured guild to draw from", "The player joins a guild.");
        }
        PlayerGuildState state = facts.state();
        TaskDefinition wanted = facts.wanted();
        if (wanted == null) {
            return NoOpenAssignment.at(guild, state.level())
                    .map(nothing -> Rule.failed(name, nothing.reason(), NoOpenAssignment.REMEDY))
                    .orElseGet(() -> Rule.passed(name, open.size() + " of the guild's " + guild.tasks().size()
                            + " Assignments are open at Guild Level " + GuildLevelText.roman(state.level())));
        }
        String saw = "it opens at Guild Level " + GuildLevelText.roman(wanted.minLevel()) + " and the player has "
                + GuildLevelText.roman(state.level());
        if (wanted.openAt(state.level())) {
            return Rule.passed(name, saw);
        }
        Integer threshold = guild.levelThresholds().get(wanted.minLevel());
        return Rule.failed(name, saw, threshold == null
                ? "Nothing: the guild has no Guild Level " + GuildLevelText.roman(wanted.minLevel()) + "."
                : "The player earns " + Math.max(0, threshold - state.xp()) + " more Guild XP.");
    }
}
