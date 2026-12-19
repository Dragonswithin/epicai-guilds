package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildMemberSnapshot;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.bukkit.entity.Player;

/**
 * The player-state domain of the trusted-API probe: sets an online member's Guild XP one higher,
 * offers the same operation ID for two higher, then takes the one back as a delta. That runs
 * {@code GuildRepository.mutatePlayerStateForCaller} behind the player's mutation gate and
 * publishes to the cache, so unlike the stock domain it has a cache to agree with. An online
 * member read answers from that cache, so the cache check means something only on the mutation
 * callbacks; the driver's snapshots compare the member with SQLite.
 *
 * <p>Uses the online {@link Player} overload, the one a plugin holding a player calls, and
 * refuses a target who is not a member: this domain proves a mutation, not membership. The
 * player is the session the run started on. Stateless otherwise; the API answers on the server
 * thread, and {@link #cacheJson} must be called there.
 */
final class GuildXpProbeDomain implements TrustedProbeDomain<GuildMemberSnapshot> {
    private static final int ADDED = 1;
    private static final int CONFLICTING = 2;

    private final EpicAiGuildsApi api;
    private final Player player;

    GuildXpProbeDomain(EpicAiGuildsApi api, Player player) {
        this.api = api;
        this.player = player;
    }

    @Override
    public String name() {
        return "guild-xp";
    }

    @Override
    public String target() {
        return player.getUniqueId().toString();
    }

    @Override
    public void read(GuildApiCallback<GuildMemberSnapshot> done) {
        api.member(player.getUniqueId(), done);
    }

    @Override
    public String refusal(GuildMemberSnapshot baseline) {
        if (!baseline.hasGuild()) {
            return "the player is not in a guild";
        }
        return baseline.guildXp() > Integer.MAX_VALUE - ADDED - CONFLICTING
                ? "Guild XP is too close to the integer limit"
                : null;
    }

    @Override
    public boolean committed(GuildMemberSnapshot state, GuildMemberSnapshot baseline) {
        return sameBoundary(state, baseline) && state.guildXp() == baseline.guildXp() + ADDED;
    }

    @Override
    public boolean unchanged(GuildMemberSnapshot state, GuildMemberSnapshot baseline) {
        return sameBoundary(state, baseline)
                && state.guildXp() == baseline.guildXp()
                && state.guildLevel() == baseline.guildLevel();
    }

    @Override
    public void mutate(
            UUID operationId,
            GuildMemberSnapshot baseline,
            String source,
            GuildApiCallback<GuildMemberSnapshot> done
    ) {
        api.setGuildXp(operationId, player, baseline.guildXp() + ADDED, source, done);
    }

    @Override
    public void conflict(
            UUID operationId,
            GuildMemberSnapshot baseline,
            String source,
            GuildApiCallback<GuildMemberSnapshot> done
    ) {
        api.setGuildXp(operationId, player, baseline.guildXp() + CONFLICTING, source, done);
    }

    @Override
    public void restore(UUID operationId, String source, GuildApiCallback<GuildMemberSnapshot> done) {
        api.addGuildXp(operationId, player, -ADDED, source, done);
    }

    @Override
    public Map<String, Object> json(GuildMemberSnapshot state) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("playerUuid", state.playerUuid().toString());
        json.put("playerName", state.playerName());
        json.put("guildId", state.guildId());
        json.put("guildXp", state.guildXp());
        json.put("guildLevel", state.guildLevel());
        json.put("joinedAt", String.valueOf(state.joinedAt()));
        json.put("updatedAt", String.valueOf(state.updatedAt()));
        json.put("lastSwitchAt", String.valueOf(state.lastSwitchAt()));
        return json;
    }

    @Override
    public Map<String, Object> cacheJson() {
        return api.cachedMember(player).map(this::json).orElse(null);
    }

    @Override
    public boolean concernsPlayer(UUID playerUuid) {
        return player.getUniqueId().equals(playerUuid);
    }

    private static boolean sameBoundary(GuildMemberSnapshot state, GuildMemberSnapshot baseline) {
        return Objects.equals(state.playerUuid(), baseline.playerUuid())
                && Objects.equals(state.guildId(), baseline.guildId())
                && Objects.equals(state.joinedAt(), baseline.joinedAt())
                && Objects.equals(state.lastSwitchAt(), baseline.lastSwitchAt());
    }
}
