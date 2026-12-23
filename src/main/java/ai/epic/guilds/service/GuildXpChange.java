package ai.epic.guilds.service;

import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.PlayerGuildState;

/**
 * A change of one member's Guild XP that {@link GuildService} has worked out and not stored.
 *
 * @param state the member as Guilds knows them now
 * @param guild the member's guild
 * @param newXp the Guild XP to store, never below 0
 * @param newLevel the Guild Level that follows from it
 */
public record GuildXpChange(PlayerGuildState state, GuildDefinition guild, int newXp, int newLevel) {
}
