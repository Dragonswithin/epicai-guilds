package ai.epic.guilds.tools;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStatus;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.KitDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.service.GuildLevelText;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.GuildXpChange;
import ai.epic.guilds.service.NoOpenAssignment;
import ai.epic.guilds.service.PlayerStanding;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.bukkit.entity.Player;

/**
 * The changes that an AI assistant can make to one connected member of a guild: setting the Guild XP,
 * starting the guild progress again, and replacing or deleting the Assignment set.
 * {@link GuildToolChanges} has those to the guilds, and adds these to the catalog.
 *
 * <p>{@link GuildService} decides and acts, as it does for the administrator's commands. This class
 * asks it whether the change can start, puts into words what the player loses, and reads the result
 * back. A plan is permanent when it deletes Assignments, a streak or the claims that Kit cooldowns run
 * from, because nothing brings those back. The same operation is an ordinary change for a player who
 * has none of them.
 *
 * <p>Everything runs on the server thread and from memory, which holds what storage has confirmed.
 * Saving mostly ends after the tick. Then {@code after} holds the state as it still is and what is
 * being saved, and the server log says how it ended.
 */
final class MemberToolChanges {
    private final GuildToolSources sources;
    private final GuildToolActions actions;

    private MemberToolChanges(GuildToolSources sources, GuildToolActions actions) {
        this.sources = sources;
        this.actions = actions;
    }

    /** Adds the changes to the catalog. */
    static ToolCatalog.Builder addTo(ToolCatalog.Builder catalog, GuildToolSources sources, GuildToolActions actions) {
        MemberToolChanges changes = new MemberToolChanges(sources, actions);
        List<ToolCatalog.Field> player = List.of(GuildToolActions.CONNECTED);
        return catalog
                .change("set_guild_xp", "Set a player's Guild XP",
                        "Sets the Guild XP of a connected player who is in a guild, and with it the Guild Level. It sets the "
                                + "amount and does not add: read member first to work a new one out. Saving ends after "
                                + "the answer, and member shows the result.",
                        List.of(GuildToolActions.CONNECTED, ToolCatalog.Field.integer("xp",
                                "The Guild XP to have afterwards, in all", 0, Integer.MAX_VALUE, 0).mandatory()),
                        changes::setGuildXp)
                .change("reset_progress", "Reset a player's guild progress",
                        "Starts a connected player's guild progress again, as /epicaiguilds progress reset does: 0 Guild XP, "
                                + "Guild Level I, and neither Assignments nor a streak nor Kit cooldowns. Nothing brings "
                                + "those three back. The player stays in the guild. Saving ends after the answer, and "
                                + "member shows the result.",
                        player, changes::resetProgress)
                .change("reroll_assignment", "Replace a player's Assignment set",
                        "Gives a connected player a new Assignment set at once, as /epicaiguilds assignment reroll does. The "
                                + "plugin draws it, and nobody can choose. Nothing brings the old set and its progress "
                                + "back. Saving ends after the answer, and member shows the new set.",
                        player, changes::rerollAssignment)
                .change("clear_assignment", "Delete a player's Assignment set",
                        "Deletes a connected player's Assignment set, as /epicaiguilds assignment clear does. Nothing brings "
                                + "the set and its progress back. The plan says when the next set comes, or why none does. "
                                + "Saving ends after the answer, and member shows the result.",
                        player, changes::clearAssignment);
    }

    private ToolCatalog.Change setGuildXp(ToolCatalog.Input input) throws ToolFailure {
        Player player = actions.connected(input.text("player"));
        UUID uuid = player.getUniqueId();
        int xp = input.integer("xp");
        GuildXpChange change = possible(player, sources.guilds().previewAdminProgress(uuid, xp));
        PlayerGuildState state = change.state();
        if (change.newXp() == state.xp() && change.newLevel() == state.level()) {
            throw GuildToolActions.refused(player.getName() + " has " + xp + " Guild XP already.");
        }
        String rank = GuildLevelText.guildRank(change.guild(), change.newLevel());
        String effect = player.getName() + " has " + change.newXp() + " Guild XP in the " + change.guild().name()
                + " Guild instead of " + state.xp() + ", and "
                + (change.newLevel() == state.level() ? "stays " + rank + "."
                        : "is " + rank + " instead of " + GuildLevelText.guildRank(change.guild(), state.level())
                                + ". The Kits, Boosts, Passive Perks and new Assignments of that Guild Level are open at once, "
                                + "and those above it are not.")
                + " Nothing is handed out or taken away, and nobody is told.";
        return new ToolCatalog.Change(effect, ToolJson.object(uuid.toString(), progress(state)), setBack(state), () -> {
            actions.make("Saving the Guild XP that an AI assistant set for " + player.getName(),
                    () -> sources.guilds().standing(uuid),
                    answer -> sources.guilds().adminSetProgress(player, xp, result -> answer.accept(result.success(),
                            result.success() ? "It is " + result.value().xp() + "." : result.message())));
            return now(uuid, standing -> progress(standing.state()),
                    ToolJson.object("guildXp", change.newXp(), "guildLevel", change.newLevel()),
                    standing -> standing.state().xp() == change.newXp());
        });
    }

    private ToolCatalog.Change resetProgress(ToolCatalog.Input input) throws ToolFailure {
        Player player = actions.connected(input.text("player"));
        UUID uuid = player.getUniqueId();
        GuildXpChange change = possible(player, sources.guilds().previewAdminProgress(uuid, 0));
        GuildDefinition guild = change.guild();
        PlayerGuildState state = change.state();
        PlayerStanding standing = sources.guilds().standing(uuid);
        List<String> deleted = deletedByReset(guild, standing);
        boolean atTheStart = change.newXp() == state.xp() && change.newLevel() == state.level();
        if (atTheStart && deleted.isEmpty()) {
            throw GuildToolActions.refused(player.getName() + " has no Guild XP, Assignments, streak or claimed Kits in the "
                    + guild.name() + " Guild, so there is nothing to reset.");
        }
        String effect = player.getName() + " starts again in the " + guild.name() + " Guild as "
                + GuildLevelText.guildRank(guild, change.newLevel()) + " with 0 Guild XP"
                + (atTheStart ? ", as now."
                        : " instead of " + state.xp() + " as " + GuildLevelText.guildRank(guild, state.level()) + ".")
                + (deleted.isEmpty() ? "" : " Deleted for good: " + String.join("; ", deleted) + ".")
                + (deleted.isEmpty() || atTheStart ? "" : " Only the Guild XP can be set again.")
                + " The player stays in the guild and keeps all items, and nobody is told. "
                + nextSet(guild, change.newLevel(), standing);
        ToolCatalog.Action reset = () -> {
            actions.make("Resetting the guild progress of " + player.getName() + " for an AI assistant",
                    () -> sources.guilds().standing(uuid),
                    answer -> sources.guilds().adminResetProgress(player, result -> answer.accept(result.success(),
                            result.success() ? "The Guild XP is " + result.value().xp() + "." : result.message())));
            return now(uuid, this::allProgress, "the reset", after -> after.state().xp() == change.newXp()
                    && after.state().level() == change.newLevel() && deletedByReset(guild, after).isEmpty());
        };
        Map<String, Object> before = ToolJson.object(uuid.toString(), allProgress(standing));
        return deleted.isEmpty()
                ? new ToolCatalog.Change(effect, before, setBack(state), reset)
                : ToolCatalog.Change.permanent(effect, before, reset);
    }

    private ToolCatalog.Change rerollAssignment(ToolCatalog.Input input) throws ToolFailure {
        Player player = actions.connected(input.text("player"));
        UUID uuid = player.getUniqueId();
        GuildDefinition guild = possible(player, sources.guilds().previewMemberChange(uuid));
        int open = possible(player, sources.guilds().previewReroll(uuid)).size();
        PlayerStanding standing = sources.guilds().standing(uuid);
        List<ActiveAssignment> old = standing.assignments();
        GuildCatalog catalog = sources.guilds().catalog();
        String effect = player.getName() + " gets " + counted(Math.min(catalog.assignmentCount(), open), "new Assignment")
                + " in the " + guild.name() + " Guild at once, for " + catalog.assignmentDuration().toHours()
                + " hours, and is told. The plugin draws from the " + open + " that are open at Guild Level "
                + GuildLevelText.roman(standing.state().level()) + ". "
                + (old.isEmpty() ? "The player has none now." : "Deleted for good: " + named(old) + ".") + keeps(standing);
        ToolCatalog.Action reroll = () -> {
            actions.make("Drawing new Assignments for " + player.getName() + " for an AI assistant",
                    () -> sources.guilds().standing(uuid),
                    answer -> sources.guilds().rerollAssignments(player, result -> answer.accept(result.success(),
                            result.success() ? "They are " + result.value().stream().map(ActiveAssignment::taskId)
                                    .collect(Collectors.joining(", ")) + "." : result.message())));
            return now(uuid, MemberToolChanges::assignments, "a new set", after -> !after.assignments().equals(old));
        };
        Map<String, Object> before = ToolJson.object(uuid.toString(), assignments(standing));
        return old.isEmpty()
                ? new ToolCatalog.Change(effect, before, "Delete the new set with clear_assignment, and with it what the player "
                        + "did for it by then. The player is then due another one, as now.", reroll)
                : ToolCatalog.Change.permanent(effect, before, reroll);
    }

    private ToolCatalog.Change clearAssignment(ToolCatalog.Input input) throws ToolFailure {
        Player player = actions.connected(input.text("player"));
        UUID uuid = player.getUniqueId();
        GuildDefinition guild = possible(player, sources.guilds().previewMemberChange(uuid));
        PlayerStanding standing = sources.guilds().standing(uuid);
        if (standing.assignments().isEmpty()) {
            throw GuildToolActions.refused(player.getName() + " has no Assignments, so there is nothing to delete.");
        }
        String effect = player.getName() + " has no Assignments in the " + guild.name() + " Guild any more, and is not told. "
                + "Deleted for good: " + named(standing.assignments()) + "." + keeps(standing) + " "
                + nextSet(guild, standing.state().level(), standing);
        return ToolCatalog.Change.permanent(effect, ToolJson.object(uuid.toString(), assignments(standing)), () -> {
            actions.make("Deleting the Assignments of " + player.getName() + " for an AI assistant",
                    () -> sources.guilds().standing(uuid),
                    answer -> sources.guilds().clearAssignments(player, result -> answer.accept(result.success(),
                            result.success() ? "The player has none now." : result.message())));
            return now(uuid, MemberToolChanges::assignments, "the deletion", after -> after.assignments().isEmpty());
        });
    }

    /** What the service would do for this player, or its refusal with what helps. */
    private static <T> T possible(Player player, GuildService.TrustedResult<T> preview) throws ToolFailure {
        if (preview.success()) {
            return preview.value();
        }
        if (preview.code().equals("not_loaded")) {
            throw new ToolFailure(ToolFailure.Code.NOT_READY, "The guild data of " + player.getName()
                    + " is still being loaded. Try again in a moment.");
        }
        throw GuildToolActions.refused(preview.message() + switch (preview.code()) {
            case "no_guild" -> " Players join a guild at its leader.";
            case "unknown_guild" -> " config.yml has to define the guild again first.";
            case "no_open_assignment" -> "";
            case "mutation_in_progress" -> " Try again in a moment.";
            default -> " member says whether an operator has to review something first. Otherwise try again in a moment.";
        });
    }

    /**
     * The player as the plugin has them now, right after a change was asked for.
     *
     * @param shown what the plan's {@code before} shows
     * @param underWay what to say is being saved, when storage has not answered yet
     * @param asAsked whether the change is there; when it is neither there nor being saved, that is a fault
     */
    private Map<String, Object> now(UUID uuid, Function<PlayerStanding, Map<String, Object>> shown, Object underWay,
            Predicate<PlayerStanding> asAsked) {
        PlayerStanding standing = sources.guilds().standing(uuid);
        Map<String, Object> answer = shown.apply(standing);
        if (standing.changeInProgress()) {
            answer.put("beingSaved", underWay);
        } else if (!asAsked.test(standing)) {
            throw new IllegalStateException("The change is neither made nor being saved");
        }
        return ToolJson.object(uuid.toString(), answer);
    }

    private static Map<String, Object> progress(PlayerGuildState state) {
        return ToolJson.object("name", state.playerName(), "guild", state.guildId(), "guildXp", state.xp(),
                "guildLevel", state.level());
    }

    private static Map<String, Object> assignments(PlayerStanding standing) {
        return ToolJson.object("name", standing.state().playerName(), "guild", standing.state().guildId(),
                "assignments", GuildToolAnswers.storedAssignments(standing.assignments()));
    }

    /** Everything that a reset changes. */
    private Map<String, Object> allProgress(PlayerStanding standing) {
        Map<String, Object> answer = progress(standing.state());
        answer.put("assignments", GuildToolAnswers.storedAssignments(standing.assignments()));
        answer.put("streak", GuildToolAnswers.streak(standing.streak(), sources.guilds().catalog().assignmentStreakMaxDays()));
        answer.put("kitsClaimedAt", GuildToolAnswers.kitsClaimedAt(standing.kitsClaimedAt()));
        return answer;
    }

    /** What a reset deletes besides Guild XP and Guild Level, in words. */
    private List<String> deletedByReset(GuildDefinition guild, PlayerStanding standing) {
        List<String> deleted = new ArrayList<>();
        if (!standing.assignments().isEmpty()) {
            deleted.add("the Assignments " + named(standing.assignments()));
        }
        if (standing.streak().streakDays() > 0) {
            deleted.add("the Assignment streak of " + counted(standing.streak().streakDays(), "day"));
        }
        if (!standing.kitsClaimedAt().isEmpty()) {
            Map<String, KitDefinition> kits = guild.kits();
            deleted.add("the cooldowns of the claimed Kits " + standing.kitsClaimedAt().keySet().stream()
                    .map(id -> kits.containsKey(id) ? kits.get(id).name() : id)
                    .collect(Collectors.joining(", ")) + ", so that each can be claimed again at its Guild Level");
        }
        return deleted;
    }

    private String named(List<ActiveAssignment> assignments) {
        Instant now = sources.clock().instant();
        return assignments.stream()
                .map(assignment -> assignment.description() + " (" + assignment.progress() + " of " + assignment.goal() + ", "
                        + AssignmentStatus.of(assignment, now).label() + ")")
                .collect(Collectors.joining(", "));
    }

    private static String keeps(PlayerStanding standing) {
        return " The " + standing.state().xp() + " Guild XP, the streak and the Kit cooldowns stay.";
    }

    /**
     * When the next set comes to a player whose set was deleted, or why none does.
     *
     * @param guildLevel the player's Guild Level after the change
     */
    private String nextSet(GuildDefinition guild, int guildLevel, PlayerStanding standing) {
        return NoOpenAssignment.at(guild, guildLevel)
                .map(nothing -> nothing.so("the player then gets no new set"))
                .orElseGet(() -> "The player is then due a new Assignment set. "
                        + GuildToolAnswers.whenASetComes(sources.guilds().catalog(), standing));
    }

    private static String setBack(PlayerGuildState state) {
        return "Set the Guild XP to " + state.xp() + " again. What the player does until then stays done, such as claiming a "
                + "Kit of another Guild Level.";
    }

    private static String counted(long number, String of) {
        return number + " " + of + (number == 1 ? "" : "s");
    }
}
