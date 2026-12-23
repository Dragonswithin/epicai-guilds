package ai.epic.guilds.service;

import ai.epic.guilds.domain.AssignmentSelector;
import ai.epic.guilds.domain.GuildDefinition;
import java.util.Optional;

/**
 * A guild that has no Assignment for one Guild Level, so that no set can be drawn for its members
 * there. {@link GuildService} then refuses whoever asks for a new set, gives none by itself, and
 * leaves the old set as it is. {@link AssignmentSelector#openAt} decides it, from {@code config.yml}
 * and the Guild Level alone.
 *
 * <p>The words for it are here, so that the refusal, the server log, the plans of the AI tools and
 * {@link AssignmentIssueRules} give the same reason. Immutable, and equal for the same guild and
 * Guild Level, so that the service knows what it has logged already.
 *
 * @param guildId the guild's ID, as under {@code guilds} in {@code config.yml}
 * @param guildName the guild's name without the word Guild
 * @param guildLevel the Guild Level
 */
public record NoOpenAssignment(String guildId, String guildName, int guildLevel) {
    /** The code of a refusal for this reason, which the public API passes on. */
    static final String CODE = "no_open_assignment";
    /** What would change it for a player. */
    static final String REMEDY = "config.yml has to define one, or the player needs more Guild XP.";

    /**
     * Looks whether a set can be drawn for the members of a guild.
     *
     * @param guild the guild
     * @param guildLevel the members' Guild Level
     * @return this reason, or empty when at least one Assignment is open to them
     */
    public static Optional<NoOpenAssignment> at(GuildDefinition guild, int guildLevel) {
        return AssignmentSelector.openAt(guild.tasks(), guildLevel).isEmpty()
                ? Optional.of(new NoOpenAssignment(guild.id(), guild.name(), guildLevel))
                : Optional.empty();
    }

    /** The reason, without a full stop. */
    String reason() {
        return "The " + guildName + " Guild has no Assignment that is open at Guild Level " + GuildLevelText.roman(guildLevel);
    }

    /**
     * The reason, what follows from it for one player, and what would change it.
     *
     * @param consequence the rest of the sentence after "so", without a full stop
     */
    public String so(String consequence) {
        return reason() + ", so " + consequence + ". " + REMEDY;
    }

    /** What the server's operator reads in the log, with the edit that gives these members Assignments. */
    String warning() {
        return reason() + ", so its members at that level get none. Set min-level to " + guildLevel
                + (guildLevel > 1 ? " or lower" : "") + " for a task under guilds." + guildId
                + ".tasks in config.yml, then run /epicaiguilds reload.";
    }
}
