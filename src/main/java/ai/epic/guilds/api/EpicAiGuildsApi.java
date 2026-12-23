package ai.epic.guilds.api;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/**
 * Public service API for EpicAI Guilds.
 *
 * <p>Retrieve from Bukkit {@code ServicesManager}:
 * <pre>{@code
 * var provider = Bukkit.getServicesManager().getRegistration(EpicAiGuildsApi.class);
 * EpicAiGuildsApi api = provider == null ? null : provider.getProvider();
 * }</pre>
 *
 * <p>Mutation methods are trusted server-owner APIs. They do not perform player permission checks.
 * Every high-value mutation requires a globally unique caller-supplied operation ID. A caller that
 * loses its callback must retry the same logical request with the same ID; reusing an ID for a
 * different request is rejected. A successful later retry returns code {@code replayed} with the
 * exact stored result snapshot and does not repeat cancellable or post-commit events.
 */
public interface EpicAiGuildsApi {
    GuildApiVersion apiVersion();

    Set<GuildApiFeature> supportedFeatures();

    Collection<GuildSnapshot> guilds();

    Optional<GuildSnapshot> guild(String guildId);

    void member(UUID playerUuid, GuildApiCallback<GuildMemberSnapshot> callback);

    Optional<GuildMemberSnapshot> cachedMember(Player player);

    /**
     * Reads a player's Assignment set. It is empty for a player who has none, and a set that has run
     * out ({@link GuildAssignmentSnapshot#expiresAt()}) stays until the next one is given. None is
     * given, also after joining or switching, while the guild has no Assignment that is open at the
     * member's Guild Level.
     */
    void assignments(UUID playerUuid, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback);

    void shopStock(String guildId, GuildApiCallback<GuildShopStockSnapshot> callback);

    void guildLeaders(GuildApiCallback<Collection<GuildLeaderSnapshot>> callback);

    void joinGuild(UUID operationId, Player player, String guildId, String source, GuildApiCallback<GuildMemberSnapshot> callback);

    void switchGuild(UUID operationId, Player player, String guildId, String source, GuildApiCallback<GuildMemberSnapshot> callback);

    void leaveGuild(UUID operationId, Player player, String source, GuildApiCallback<GuildMemberSnapshot> callback);

    void setGuildXp(UUID operationId, Player player, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback);

    void addGuildXp(UUID operationId, Player player, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback);

    void resetGuildProgress(UUID operationId, Player player, String source, GuildApiCallback<GuildMemberSnapshot> callback);

    void setGuildXp(UUID operationId, UUID playerUuid, String playerName, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback);

    void addGuildXp(UUID operationId, UUID playerUuid, String playerName, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback);

    void resetGuildProgress(UUID operationId, UUID playerUuid, String playerName, String source, GuildApiCallback<GuildMemberSnapshot> callback);

    /**
     * Gives a guild member a newly drawn Assignment set at once. The old set is deleted with its
     * progress.
     *
     * <p>When the guild has no Assignment that is open at the member's Guild Level, there is nothing to
     * draw. The call then fails with code {@code no_open_assignment}, and the old set stays as it is.
     * The refusal is not stored: a retry with the same operation ID is a new attempt, which can
     * succeed once an Assignment is open.
     */
    void rerollAssignments(UUID operationId, Player player, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback);

    /**
     * As {@link #rerollAssignments(UUID, Player, String, GuildApiCallback)}, also for a member who is
     * not connected.
     */
    void rerollAssignments(UUID operationId, UUID playerUuid, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback);

    void clearAssignments(UUID operationId, Player player, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback);

    void clearAssignments(UUID operationId, UUID playerUuid, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback);

    void recordAssignmentProgress(UUID operationId, Player player, GuildAssignmentProgressRequest request, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback);

    void claimKit(UUID operationId, Player player, String kitId, String source, GuildApiCallback<GuildApiResult> callback);

    void activateBoost(UUID operationId, Player player, String boostKey, String source, GuildApiCallback<GuildApiResult> callback);

    void setPassivePerk(Player player, String guildId, String perkKey, boolean enabled, String source, GuildApiCallback<GuildApiResult> callback);

    void togglePassivePerk(Player player, String guildId, String perkKey, String source, GuildApiCallback<GuildApiResult> callback);

    void openGuildMenu(Player player, String source, GuildApiCallback<GuildApiResult> callback);

    void openGuildShop(Player player, String guildId, int page, String source, GuildApiCallback<GuildApiResult> callback);

    void openGuildProgression(Player player, String guildId, String source, GuildApiCallback<GuildApiResult> callback);

    void addGuildShopStock(UUID operationId, String guildId, Map<Material, Integer> materials, Map<GuildPotionStockKey, Integer> potions, String source, GuildApiCallback<GuildShopStockSnapshot> callback);

    void removeGuildShopStock(UUID operationId, String guildId, Map<Material, Integer> materials, Map<GuildPotionStockKey, Integer> potions, String source, GuildApiCallback<GuildShopStockSnapshot> callback);

    void setGuildShopStock(UUID operationId, String guildId, Map<Material, Integer> materials, Map<GuildPotionStockKey, Integer> potions, String source, GuildApiCallback<GuildShopStockSnapshot> callback);

    void clearGuildShopStock(UUID operationId, String guildId, String source, GuildApiCallback<GuildShopStockSnapshot> callback);

    void clearAllGuildShopStock(UUID operationId, String source, GuildApiCallback<GuildApiResult> callback);

    void spawnGuildLeader(String guildId, Location location, String source, GuildApiCallback<GuildLeaderSnapshot> callback);

    void removeGuildLeader(long leaderId, String source, GuildApiCallback<GuildApiResult> callback);

    void restoreGuildLeaders(String source, GuildApiCallback<GuildApiResult> callback);
}
