package ai.epic.guilds.service;

import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildApiFeature;
import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.api.GuildApiResult;
import ai.epic.guilds.api.GuildApiVersion;
import ai.epic.guilds.api.GuildAssignmentProgressRequest;
import ai.epic.guilds.api.GuildAssignmentSnapshot;
import ai.epic.guilds.api.GuildLeaderSnapshot;
import ai.epic.guilds.api.GuildMemberSnapshot;
import ai.epic.guilds.api.GuildPotionStockKey;
import ai.epic.guilds.api.GuildShopStockSnapshot;
import ai.epic.guilds.api.GuildSnapshot;
import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.api.event.GuildShopStockChangeEvent;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.service.GuildService.TrustedResult;
import ai.epic.guilds.service.GuildService.TrustedShopStock;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * The {@link EpicAiGuildsApi} service Guilds registers with Bukkit's service manager: read-only
 * snapshots of guilds, members, Assignments, shop stock and leaders, and the trusted mutations,
 * which it hands to {@link BukkitEpicAiGuildsApiOperationCoordinator} for operation-id replay and
 * to {@link GuildService} for the rules. What things are worth is not served here: it is
 * EpicAI-Core's economy service.
 */
public final class BukkitEpicAiGuildsApi implements EpicAiGuildsApi {
    // 3.0: EpicAI Guilds identity (ai.epic.guilds packages, EpicAI-Guilds service owner), leader owner keys
    // epicai-guilds:guild-leader/<id> and epicAiAgentId as the EpicAI-Core actor id; entityUuid is no longer reported.
    // 4.0: the trade reference values and TRADE_REFERENCE_VALUES are gone; what things are worth is
    // EpicAI-Core's economy service (EpicAiCoreApi.economy()), which consumers read themselves.
    private static final GuildApiVersion API_VERSION = new GuildApiVersion(4, 0);
    private static final Set<GuildApiFeature> FEATURES = Set.copyOf(EnumSet.allOf(GuildApiFeature.class));

    private final GuildService guildService;
    private final BukkitEpicAiGuildsApiCoordinator apiCoordinator;
    private final BukkitEpicAiGuildsApiResponseCoordinator responseCoordinator;
    private final BukkitEpicAiGuildsApiOperationCoordinator operationCoordinator;

    public BukkitEpicAiGuildsApi(JavaPlugin plugin, GuildService guildService, LeaderService leaderService) {
        this.guildService = guildService;
        this.apiCoordinator = new BukkitEpicAiGuildsApiCoordinator(plugin, guildService);
        this.responseCoordinator = new BukkitEpicAiGuildsApiResponseCoordinator();
        this.operationCoordinator = new BukkitEpicAiGuildsApiOperationCoordinator(apiCoordinator, responseCoordinator, guildService, leaderService);
    }

    @Override
    public GuildApiVersion apiVersion() {
        return API_VERSION;
    }

    @Override
    public Set<GuildApiFeature> supportedFeatures() {
        return FEATURES;
    }

    @Override
    public Collection<GuildSnapshot> guilds() {
        GuildCatalog catalog = guildService.catalog();
        if (catalog == null) {
            return List.of();
        }
        return catalog.allGuilds().stream().map(this::snapshot).toList();
    }

    @Override
    public Optional<GuildSnapshot> guild(String guildId) {
        GuildCatalog catalog = guildService.catalog();
        if (catalog == null) {
            return Optional.empty();
        }
        return catalog.guild(guildId).map(this::snapshot);
    }

    @Override
    public void member(UUID playerUuid, GuildApiCallback<GuildMemberSnapshot> callback) {
        guildService.trustedMember(playerUuid, result -> complete(callback, mapMemberResult(result)));
    }

    @Override
    public Optional<GuildMemberSnapshot> cachedMember(Player player) {
        if (player == null) {
            return Optional.empty();
        }
        PlayerGuildState state = guildService.cachedState(player);
        return state == null ? Optional.empty() : Optional.of(snapshot(state));
    }

    @Override
    public void assignments(UUID playerUuid, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback) {
        guildService.trustedAssignments(playerUuid, result -> complete(callback, mapAssignmentsResult(result)));
    }

    @Override
    public void shopStock(String guildId, GuildApiCallback<GuildShopStockSnapshot> callback) {
        guildService.trustedShopStock(guildId, result -> complete(callback, mapStockResult(guildId, result)));
    }

    @Override
    public void guildLeaders(GuildApiCallback<Collection<GuildLeaderSnapshot>> callback) {
        operationCoordinator.guildLeaders(callback);
    }

    @Override
    public void joinGuild(UUID operationId, Player player, String guildId, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        operationCoordinator.joinGuild(operationId, player, guildId, source, callback);
    }

    @Override
    public void switchGuild(UUID operationId, Player player, String guildId, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        operationCoordinator.switchGuild(operationId, player, guildId, source, callback);
    }

    @Override
    public void leaveGuild(UUID operationId, Player player, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        operationCoordinator.leaveGuild(operationId, player, source, callback);
    }

    @Override
    public void setGuildXp(UUID operationId, Player player, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        operationCoordinator.setGuildXp(operationId, player, guildXp, source, callback);
    }

    @Override
    public void addGuildXp(UUID operationId, Player player, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        operationCoordinator.addGuildXp(operationId, player, guildXp, source, callback);
    }

    @Override
    public void resetGuildProgress(UUID operationId, Player player, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        operationCoordinator.resetGuildProgress(operationId, player, source, callback);
    }

    @Override
    public void setGuildXp(UUID operationId, UUID playerUuid, String playerName, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        operationCoordinator.setGuildXp(operationId, playerUuid, playerName, guildXp, source, callback);
    }

    @Override
    public void addGuildXp(UUID operationId, UUID playerUuid, String playerName, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        operationCoordinator.addGuildXp(operationId, playerUuid, playerName, guildXp, source, callback);
    }

    @Override
    public void resetGuildProgress(UUID operationId, UUID playerUuid, String playerName, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        operationCoordinator.resetGuildProgress(operationId, playerUuid, playerName, source, callback);
    }

    @Override
    public void rerollAssignments(UUID operationId, Player player, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback) {
        operationCoordinator.rerollAssignments(operationId, player, source, callback);
    }

    @Override
    public void rerollAssignments(UUID operationId, UUID playerUuid, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback) {
        operationCoordinator.rerollAssignments(operationId, playerUuid, source, callback);
    }

    @Override
    public void clearAssignments(UUID operationId, Player player, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback) {
        operationCoordinator.clearAssignments(operationId, player, source, callback);
    }

    @Override
    public void clearAssignments(UUID operationId, UUID playerUuid, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback) {
        operationCoordinator.clearAssignments(operationId, playerUuid, source, callback);
    }

    @Override
    public void recordAssignmentProgress(UUID operationId, Player player, GuildAssignmentProgressRequest request, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback) {
        operationCoordinator.recordAssignmentProgress(operationId, player, request, source, callback);
    }

    @Override
    public void claimKit(UUID operationId, Player player, String kitId, String source, GuildApiCallback<GuildApiResult> callback) {
        operationCoordinator.claimKit(operationId, player, kitId, source, callback);
    }

    @Override
    public void activateBoost(UUID operationId, Player player, String boostKey, String source, GuildApiCallback<GuildApiResult> callback) {
        operationCoordinator.activateBoost(operationId, player, boostKey, source, callback);
    }

    @Override
    public void setPassivePerk(Player player, String guildId, String perkKey, boolean enabled, String source, GuildApiCallback<GuildApiResult> callback) {
        operationCoordinator.setPassivePerk(player, guildId, perkKey, enabled, source, callback);
    }

    @Override
    public void togglePassivePerk(Player player, String guildId, String perkKey, String source, GuildApiCallback<GuildApiResult> callback) {
        operationCoordinator.togglePassivePerk(player, guildId, perkKey, source, callback);
    }

    @Override
    public void openGuildMenu(Player player, String source, GuildApiCallback<GuildApiResult> callback) {
        operationCoordinator.openGuildMenu(player, source, callback);
    }

    @Override
    public void openGuildShop(Player player, String guildId, int page, String source, GuildApiCallback<GuildApiResult> callback) {
        operationCoordinator.openGuildShop(player, guildId, page, source, callback);
    }

    @Override
    public void openGuildProgression(Player player, String guildId, String source, GuildApiCallback<GuildApiResult> callback) {
        operationCoordinator.openGuildProgression(player, guildId, source, callback);
    }

    @Override
    public void addGuildShopStock(UUID operationId, String guildId, Map<Material, Integer> materials, Map<GuildPotionStockKey, Integer> potions, String source, GuildApiCallback<GuildShopStockSnapshot> callback) {
        operationCoordinator.changeStock(operationId, guildId, materials, potions, source, callback, GuildShopStockChangeEvent.Action.ADD);
    }

    @Override
    public void removeGuildShopStock(UUID operationId, String guildId, Map<Material, Integer> materials, Map<GuildPotionStockKey, Integer> potions, String source, GuildApiCallback<GuildShopStockSnapshot> callback) {
        operationCoordinator.changeStock(operationId, guildId, materials, potions, source, callback, GuildShopStockChangeEvent.Action.REMOVE);
    }

    @Override
    public void setGuildShopStock(UUID operationId, String guildId, Map<Material, Integer> materials, Map<GuildPotionStockKey, Integer> potions, String source, GuildApiCallback<GuildShopStockSnapshot> callback) {
        operationCoordinator.changeStock(operationId, guildId, materials, potions, source, callback, GuildShopStockChangeEvent.Action.SET);
    }

    @Override
    public void clearGuildShopStock(UUID operationId, String guildId, String source, GuildApiCallback<GuildShopStockSnapshot> callback) {
        operationCoordinator.clearGuildShopStock(operationId, guildId, source, callback);
    }

    @Override
    public void clearAllGuildShopStock(UUID operationId, String source, GuildApiCallback<GuildApiResult> callback) {
        operationCoordinator.clearAllGuildShopStock(operationId, source, callback);
    }

    @Override
    public void spawnGuildLeader(String guildId, Location location, String source, GuildApiCallback<GuildLeaderSnapshot> callback) {
        operationCoordinator.spawnGuildLeader(guildId, location, source, callback);
    }

    @Override
    public void removeGuildLeader(long leaderId, String source, GuildApiCallback<GuildApiResult> callback) {
        operationCoordinator.removeGuildLeader(leaderId, source, callback);
    }

    @Override
    public void restoreGuildLeaders(String source, GuildApiCallback<GuildApiResult> callback) {
        operationCoordinator.restoreGuildLeaders(source, callback);
    }

    private GuildSnapshot snapshot(GuildDefinition guild) {
        return responseCoordinator.snapshot(guild);
    }

    private GuildMemberSnapshot snapshot(PlayerGuildState state) {
        return responseCoordinator.snapshot(state);
    }

    private GuildAssignmentSnapshot snapshot(ActiveAssignment assignment) {
        return responseCoordinator.snapshot(assignment);
    }

    private GuildShopStockSnapshot snapshot(String guildId, TrustedShopStock stock) {
        return responseCoordinator.snapshot(guildId, stock);
    }

    private GuildLeaderSnapshot snapshot(LeaderRecord record) {
        return responseCoordinator.snapshot(record);
    }

    private GuildApiResponse<GuildMemberSnapshot> mapMemberResult(TrustedResult<PlayerGuildState> result) {
        return responseCoordinator.mapMemberResult(result);
    }

    private GuildApiResponse<Collection<GuildAssignmentSnapshot>> mapAssignmentsResult(TrustedResult<List<ActiveAssignment>> result) {
        return responseCoordinator.mapAssignmentsResult(result);
    }

    private GuildApiResponse<GuildShopStockSnapshot> mapStockResult(String guildId, TrustedResult<TrustedShopStock> result) {
        return responseCoordinator.mapStockResult(guildId, result);
    }

    private <T> void complete(GuildApiCallback<T> callback, GuildApiResponse<T> response) {
        apiCoordinator.complete(callback, response);
    }
}
