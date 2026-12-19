package ai.epic.guilds.service;

import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.api.GuildApiResult;
import ai.epic.guilds.api.GuildAssignmentSnapshot;
import ai.epic.guilds.api.GuildLeaderSnapshot;
import ai.epic.guilds.api.GuildAssignmentProgressRequest;
import ai.epic.guilds.api.event.GuildAssignmentCompleteEvent;
import ai.epic.guilds.api.event.GuildAssignmentProgressEvent;
import ai.epic.guilds.api.event.GuildBoostUseEvent;
import ai.epic.guilds.api.event.GuildLeaderChangeEvent;
import ai.epic.guilds.api.event.GuildJoinEvent;
import ai.epic.guilds.api.event.GuildKitClaimEvent;
import ai.epic.guilds.api.event.GuildLeaveEvent;
import ai.epic.guilds.api.event.GuildPassivePerkToggleEvent;
import ai.epic.guilds.api.event.GuildShopStockChangeEvent;
import ai.epic.guilds.api.event.GuildShopStockChangedEvent;
import ai.epic.guilds.api.event.GuildSwitchEvent;
import ai.epic.guilds.api.event.GuildXpChangeEvent;
import ai.epic.guilds.api.GuildMemberSnapshot;
import ai.epic.guilds.api.GuildPotionStockKey;
import ai.epic.guilds.api.GuildShopStockSnapshot;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.Leveling;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.service.GuildService.TrustedResult;
import ai.epic.guilds.service.GuildService.TrustedShopStock;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/**
 * Carries out {@link BukkitEpicAiGuildsApi}'s trusted operations: each starts on the server thread
 * through {@link BukkitEpicAiGuildsApiCoordinator#runMain}, validates its inputs, fires its
 * cancellable events, calls {@link GuildService} or {@link LeaderService}, and answers its callback
 * with a response from {@link BukkitEpicAiGuildsApiResponseCoordinator}.
 */
final class BukkitEpicAiGuildsApiOperationCoordinator {
    private final BukkitEpicAiGuildsApiCoordinator apiCoordinator;
    private final BukkitEpicAiGuildsApiResponseCoordinator responseCoordinator;
    private final GuildService guildService;
    private final LeaderService leaderService;

    BukkitEpicAiGuildsApiOperationCoordinator(
            BukkitEpicAiGuildsApiCoordinator apiCoordinator,
            BukkitEpicAiGuildsApiResponseCoordinator responseCoordinator,
            GuildService guildService,
            LeaderService leaderService
    ) {
        this.apiCoordinator = apiCoordinator;
        this.responseCoordinator = responseCoordinator;
        this.guildService = guildService;
        this.leaderService = leaderService;
    }

    void guildLeaders(GuildApiCallback<Collection<GuildLeaderSnapshot>> callback) {
        leaderService.leadersAsync(leaders ->
                apiCoordinator.complete(callback, GuildApiResponse.ok(
                        "ok",
                        "Loaded guild leaders.",
                        leaders.stream().map(responseCoordinator::snapshot).toList()
                )));
    }

    void joinGuild(UUID operationId, Player player, String guildId, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        runPlayerMutation(operationId, player, source, callback, () ->
                guildService.trustedJoinGuild(
                        operationId,
                        player,
                        guildId,
                        (state, targetGuildId) -> {
                            GuildJoinEvent event = new GuildJoinEvent(player, targetGuildId, source);
                            apiCoordinator.emit(event);
                            if (event.isCancelled()) {
                                return false;
                            }
                            apiCoordinator.logTrusted("join guild", source);
                            return true;
                        },
                        result -> apiCoordinator.complete(
                                callback, responseCoordinator.mapMemberResult(result))
                ));
    }

    void switchGuild(UUID operationId, Player player, String guildId, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        runPlayerMutation(operationId, player, source, callback, () ->
                guildService.trustedSwitchGuild(
                        operationId,
                        player,
                        guildId,
                        (state, targetGuildId) -> {
                            GuildSwitchEvent event = new GuildSwitchEvent(
                                    player, state.guildId(), targetGuildId, source);
                            apiCoordinator.emit(event);
                            if (event.isCancelled()) {
                                return false;
                            }
                            apiCoordinator.logTrusted("switch guild", source);
                            return true;
                        },
                        result -> apiCoordinator.complete(
                                callback, responseCoordinator.mapMemberResult(result))
                ));
    }

    void leaveGuild(UUID operationId, Player player, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        runPlayerMutation(operationId, player, source, callback, () ->
                guildService.trustedLeaveGuild(
                        operationId,
                        player,
                        (state, ignored) -> {
                            GuildLeaveEvent event = new GuildLeaveEvent(
                                    player, state.guildId(), source);
                            apiCoordinator.emit(event);
                            if (event.isCancelled()) {
                                return false;
                            }
                            apiCoordinator.logTrusted("leave guild", source);
                            return true;
                        },
                        result -> apiCoordinator.complete(
                                callback, responseCoordinator.mapMemberResult(result))
                ));
    }

    void setGuildXp(UUID operationId, Player player, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        runPlayerMutation(operationId, player, source, callback, () ->
                changeGuildXp(operationId, player.getUniqueId(), player.getName(), player, guildXp, source, false, callback));
    }

    void addGuildXp(UUID operationId, Player player, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        runPlayerMutation(operationId, player, source, callback, () -> changeGuildXpBy(
                operationId,
                player.getUniqueId(),
                player.getName(),
                player,
                guildXp,
                source,
                callback
        ));
    }

    void resetGuildProgress(UUID operationId, Player player, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        runPlayerMutation(operationId, player, source, callback, () ->
                changeGuildXp(operationId, player.getUniqueId(), player.getName(), player, 0, source, true, callback));
    }

    void setGuildXp(UUID operationId, UUID playerUuid, String playerName, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        runSourceMutation(operationId, source, callback, () ->
                changeGuildXp(operationId, playerUuid, playerName, player(playerUuid), guildXp, source, false, callback));
    }

    void addGuildXp(UUID operationId, UUID playerUuid, String playerName, int guildXp, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        runSourceMutation(operationId, source, callback, () -> changeGuildXpBy(
                operationId,
                playerUuid,
                playerName,
                player(playerUuid),
                guildXp,
                source,
                callback
        ));
    }

    void resetGuildProgress(UUID operationId, UUID playerUuid, String playerName, String source, GuildApiCallback<GuildMemberSnapshot> callback) {
        runSourceMutation(operationId, source, callback, () ->
                changeGuildXp(operationId, playerUuid, playerName, player(playerUuid), 0, source, true, callback));
    }

    void rerollAssignments(UUID operationId, Player player, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback) {
        runPlayerMutation(operationId, player, source, callback, () -> {
            apiCoordinator.logTrusted("reroll assignments", source);
            guildService.trustedRerollAssignments(operationId, player.getUniqueId(), result -> apiCoordinator.complete(callback, responseCoordinator.mapAssignmentsResult(result)));
        });
    }

    void rerollAssignments(UUID operationId, UUID playerUuid, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback) {
        runSourceMutation(operationId, source, callback, () -> {
            apiCoordinator.logTrusted("reroll assignments", source);
            guildService.trustedRerollAssignments(operationId, playerUuid, result -> apiCoordinator.complete(callback, responseCoordinator.mapAssignmentsResult(result)));
        });
    }

    void clearAssignments(UUID operationId, Player player, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback) {
        runPlayerMutation(operationId, player, source, callback, () -> {
            apiCoordinator.logTrusted("clear assignments", source);
            guildService.trustedClearAssignments(operationId, player.getUniqueId(), result -> apiCoordinator.complete(callback, responseCoordinator.mapAssignmentsResult(result)));
        });
    }

    void clearAssignments(UUID operationId, UUID playerUuid, String source, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback) {
        runSourceMutation(operationId, source, callback, () -> {
            apiCoordinator.logTrusted("clear assignments", source);
            guildService.trustedClearAssignments(operationId, playerUuid, result -> apiCoordinator.complete(callback, responseCoordinator.mapAssignmentsResult(result)));
        });
    }

    void claimKit(UUID operationId, Player player, String kitId, String source, GuildApiCallback<GuildApiResult> callback) {
        runPlayerMutation(operationId, player, source, callback, () -> {
            apiCoordinator.logTrusted("claim kit", source);
            guildService.trustedClaimKit(
                    operationId,
                    player,
                    kitId,
                    source,
                    result -> apiCoordinator.complete(callback, responseCoordinator.mapResult(result))
            );
        });
    }

    void activateBoost(UUID operationId, Player player, String boostKey, String source, GuildApiCallback<GuildApiResult> callback) {
        runPlayerMutation(operationId, player, source, callback, () -> {
            apiCoordinator.logTrusted("activate boost", source);
            guildService.trustedActivateBoost(
                    operationId,
                    player,
                    boostKey,
                    source,
                    result -> apiCoordinator.complete(callback, responseCoordinator.mapResult(result))
            );
        });
    }

    void setPassivePerk(Player player, String guildId, String perkKey, boolean enabled, String source, GuildApiCallback<GuildApiResult> callback) {
        runPlayerOperation(player, source, callback, () -> {
            if (apiCoordinator.cancelled(new GuildPassivePerkToggleEvent(player, guildId, perkKey, enabled, source), callback)) {
                return;
            }
            apiCoordinator.logTrusted("set passive perk", source);
            guildService.trustedSetPassivePerk(player, guildId, perkKey, enabled, result -> apiCoordinator.complete(callback, responseCoordinator.mapResult(result)));
        });
    }

    void togglePassivePerk(Player player, String guildId, String perkKey, String source, GuildApiCallback<GuildApiResult> callback) {
        runPlayerOperation(player, source, callback, () -> {
            boolean enabled = !guildService.passivePerkEnabled(player, guildId, perkKey);
            setPassivePerk(player, guildId, perkKey, enabled, source, callback);
        });
    }

    void openGuildMenu(Player player, String source, GuildApiCallback<GuildApiResult> callback) {
        runPlayerOperation(player, source, callback, () -> {
            guildService.openPlayerGuildMenu(player);
            apiCoordinator.complete(callback, responseCoordinator.mapResult(TrustedResult.ok("ok", "Opened guild menu.", GuildApiResult.ok("ok", "Opened guild menu."))));
        });
    }

    void openGuildShop(Player player, String guildId, int page, String source, GuildApiCallback<GuildApiResult> callback) {
        runPlayerOperation(player, source, callback, () -> {
            guildService.openShopPage(player, guildId, Math.max(0, page));
            apiCoordinator.complete(callback, responseCoordinator.mapResult(TrustedResult.ok("ok", "Opened guild shop.", GuildApiResult.ok("ok", "Opened guild shop."))));
        });
    }

    void openGuildProgression(Player player, String guildId, String source, GuildApiCallback<GuildApiResult> callback) {
        runPlayerOperation(player, source, callback, () -> {
            guildService.openGuildProgression(player, guildId);
            apiCoordinator.complete(callback, responseCoordinator.mapResult(TrustedResult.ok("ok", "Opened guild progression.", GuildApiResult.ok("ok", "Opened guild progression."))));
        });
    }

    void clearGuildShopStock(UUID operationId, String guildId, String source, GuildApiCallback<GuildShopStockSnapshot> callback) {
        runSourceMutation(operationId, source, callback, () -> {
            GuildShopStockChangeEvent.Action action = GuildShopStockChangeEvent.Action.CLEAR_GUILD;
            String fingerprint = TrustedMutationFingerprint.shopStock(
                    action, guildId, Map.of(), Map.of());
            guildService.trustedClearShopStock(
                    operationId,
                    fingerprint,
                    guildId,
                    () -> allowShopStockMutation(
                            guildId, action, Map.of(), Map.of(), source),
                    result -> completeCommittedStockChange(
                            guildId,
                            action,
                            source,
                            result,
                            callback
                    )
            );
        });
    }

    void clearAllGuildShopStock(UUID operationId, String source, GuildApiCallback<GuildApiResult> callback) {
        runSourceMutation(operationId, source, callback, () -> {
            GuildShopStockChangeEvent.Action action = GuildShopStockChangeEvent.Action.CLEAR_ALL;
            String fingerprint = TrustedMutationFingerprint.shopStock(
                    action, null, Map.of(), Map.of());
            guildService.trustedClearAllShopStock(
                    operationId,
                    fingerprint,
                    () -> allowShopStockMutation(
                            null, action, Map.of(), Map.of(), source),
                    result -> {
                try {
                    if (result.success() && "ok".equals(result.code())) {
                        Bukkit.getPluginManager().callEvent(new GuildShopStockChangedEvent(
                                null,
                                action,
                                Map.of(),
                                Map.of(),
                                source
                        ));
                    }
                } finally {
                    apiCoordinator.complete(callback, responseCoordinator.mapResult(result));
                }
            });
        });
    }

    void recordAssignmentProgress(
            UUID operationId,
            Player player,
            GuildAssignmentProgressRequest request,
            String source,
            GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback
    ) {
        runPlayerMutation(operationId, player, source, callback, () -> guildService.trustedRecordProgress(
                operationId,
                player,
                request == null ? null : request.type(),
                request == null ? null : request.material(),
                request == null ? null : request.entityType(),
                request == null ? null : request.biome(),
                request == null ? Set.of() : request.enchantments(),
                request == null ? null : request.potionType(),
                request == null ? 0 : request.amount(),
                (state, assignments) -> allowAssignmentProgressMutation(
                        player, state, assignments, request, source),
                result -> apiCoordinator.complete(
                        callback, responseCoordinator.mapAssignmentsResult(result))
        ));
    }

    void spawnGuildLeader(String guildId, Location location, String source, GuildApiCallback<GuildLeaderSnapshot> callback) {
        runSourceOperation(source, callback, () -> {
            if (location == null || location.getWorld() == null) {
                apiCoordinator.complete(callback, GuildApiResponse.fail("invalid_location", "Leader location must have a world."));
                return;
            }
            if (apiCoordinator.cancelled(new GuildLeaderChangeEvent(0L, guildId, location, GuildLeaderChangeEvent.Action.SPAWN, source), callback)) {
                return;
            }
            apiCoordinator.logTrusted("spawn guild leader", source);
            leaderService.spawnLeaderAsync(guildId, location, source, result -> {
                if (!result.success()) {
                    apiCoordinator.complete(callback, GuildApiResponse.fail(result.code(), result.message()));
                    return;
                }
                leaderService.leadersAsync(leaders -> {
                    GuildLeaderSnapshot leader = leaders.stream()
                            .filter(candidate -> candidate.id() == result.id())
                            .findFirst()
                            .map(responseCoordinator::snapshot)
                            .orElse(null);
                    apiCoordinator.complete(callback, leader == null
                            ? GuildApiResponse.fail("leader_not_found", "Spawned leader could not be loaded.")
                            : GuildApiResponse.ok("ok", "Spawned guild leader.", leader));
                });
            });
        });
    }

    void removeGuildLeader(long leaderId, String source, GuildApiCallback<GuildApiResult> callback) {
        runSourceOperation(source, callback, () -> {
            if (apiCoordinator.cancelled(new GuildLeaderChangeEvent(leaderId, null, null, GuildLeaderChangeEvent.Action.REMOVE, source), callback)) {
                return;
            }
            apiCoordinator.logTrusted("remove guild leader", source);
            leaderService.removeLeaderDetailedAsync(leaderId, source, removed -> {
                apiCoordinator.complete(callback, removed.success()
                        ? responseCoordinator.mapResult(TrustedResult.ok("ok", removed.message(), GuildApiResult.ok("ok", removed.message())))
                        : GuildApiResponse.fail(removed.code(), removed.message()));
            });
        });
    }

    void restoreGuildLeaders(String source, GuildApiCallback<GuildApiResult> callback) {
        runSourceOperation(source, callback, () -> {
            if (apiCoordinator.cancelled(new GuildLeaderChangeEvent(0L, null, null, GuildLeaderChangeEvent.Action.RESTORE, source), callback)) {
                return;
            }
            apiCoordinator.logTrusted("restore guild leaders", source);
            leaderService.restoreLeaders(source, restored -> {
                apiCoordinator.complete(callback, responseCoordinator.mapResult(TrustedResult.ok(
                        "ok", "Restored guild leaders.", GuildApiResult.ok("ok", "Restored guild leaders."))));
            });
        });
    }


    void changeGuildXp(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            Player player,
            int newGuildXp,
            String source,
            boolean resetRelatedState,
            GuildApiCallback<GuildMemberSnapshot> callback
    ) {
        if (playerUuid == null) {
            apiCoordinator.complete(callback, GuildApiResponse.fail("invalid_player", "Player UUID cannot be null."));
            return;
        }
        guildService.trustedSetGuildXp(
                operationId,
                playerUuid,
                playerName,
                Math.max(0, newGuildXp),
                resetRelatedState,
                (state, targetXp, targetLevel) -> allowGuildXpMutation(
                        playerUuid,
                        playerName,
                        player,
                        state,
                        targetXp,
                        targetLevel,
                        source,
                        resetRelatedState
                ),
                result -> apiCoordinator.complete(
                        callback, responseCoordinator.mapMemberResult(result))
        );
    }

    void changeGuildXpBy(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            Player player,
            int guildXpDelta,
            String source,
            GuildApiCallback<GuildMemberSnapshot> callback
    ) {
        if (playerUuid == null) {
            apiCoordinator.complete(callback, GuildApiResponse.fail(
                    "invalid_player", "Player UUID cannot be null."));
            return;
        }
        guildService.trustedAddGuildXp(
                operationId,
                playerUuid,
                playerName,
                guildXpDelta,
                (state, targetXp, targetLevel) -> allowGuildXpMutation(
                        playerUuid,
                        playerName,
                        player,
                        state,
                        targetXp,
                        targetLevel,
                        source,
                        false
                ),
                result -> apiCoordinator.complete(
                        callback, responseCoordinator.mapMemberResult(result))
        );
    }

    private boolean allowGuildXpMutation(
            UUID playerUuid,
            String playerName,
            Player player,
            PlayerGuildState state,
            int targetXp,
            int targetLevel,
            String source,
            boolean resetRelatedState
    ) {
        GuildXpChangeEvent event = new GuildXpChangeEvent(
                playerUuid,
                playerName == null || playerName.isBlank() ? state.playerName() : playerName,
                player,
                state.guildId(),
                state.xp(),
                targetXp,
                state.level(),
                targetLevel,
                source
        );
        apiCoordinator.emit(event);
        if (event.isCancelled()) {
            return false;
        }
        apiCoordinator.logTrusted(
                resetRelatedState ? "reset guild progress" : "change guild xp", source);
        return true;
    }

    private boolean allowAssignmentProgressMutation(
            Player player,
            PlayerGuildState state,
            List<ActiveAssignment> assignments,
            GuildAssignmentProgressRequest request,
            String source
    ) {
        GuildAssignmentProgressEvent progressEvent = new GuildAssignmentProgressEvent(
                player, state.guildId(), request, source);
        apiCoordinator.emit(progressEvent);
        if (progressEvent.isCancelled()) {
            return false;
        }
        for (ActiveAssignment assignment : assignments) {
            if (!wouldComplete(assignment, request)) {
                continue;
            }
            GuildAssignmentCompleteEvent completeEvent = new GuildAssignmentCompleteEvent(
                    player,
                    state.guildId(),
                    responseCoordinator.snapshot(assignment.withProgress(assignment.goal())),
                    source
            );
            apiCoordinator.emit(completeEvent);
            if (completeEvent.isCancelled()) {
                return false;
            }
        }
        return true;
    }

    void changeStock(
            UUID operationId,
            String guildId,
            Map<Material, Integer> materials,
            Map<GuildPotionStockKey, Integer> potions,
            String source,
            GuildApiCallback<GuildShopStockSnapshot> callback,
            GuildShopStockChangeEvent.Action action
    ) {
        runSourceMutation(operationId, source, callback, () -> {
            Map<Material, Integer> safeMaterials = responseCoordinator.positiveMaterialMap(materials);
            Map<GuildPotionStockKey, Integer> safePotions = responseCoordinator.positivePotionMap(potions);
            String fingerprint = TrustedMutationFingerprint.shopStock(
                    action, guildId, safeMaterials, safePotions);
            List<ItemAmount> itemAmounts = responseCoordinator.itemAmounts(safeMaterials);
            List<PotionStockEntry> potionEntries = responseCoordinator.potionEntries(safePotions);
            java.util.function.Consumer<GuildService.TrustedResult<GuildService.TrustedShopStock>> completion =
                    result -> completeCommittedStockChange(
                            guildId,
                            action,
                            source,
                            result,
                            callback
                    );
            switch (action) {
                case ADD -> guildService.trustedAddShopStock(
                        operationId,
                        fingerprint,
                        guildId,
                        itemAmounts,
                        potionEntries,
                        () -> allowShopStockMutation(
                                guildId, action, safeMaterials, safePotions, source),
                        completion
                );
                case REMOVE -> guildService.trustedRemoveShopStock(
                        operationId,
                        fingerprint,
                        guildId,
                        itemAmounts,
                        potionEntries,
                        () -> allowShopStockMutation(
                                guildId, action, safeMaterials, safePotions, source),
                        completion
                );
                case SET -> guildService.trustedSetShopStock(
                        operationId,
                        fingerprint,
                        guildId,
                        itemAmounts,
                        potionEntries,
                        () -> allowShopStockMutation(
                                guildId, action, safeMaterials, safePotions, source),
                        completion
                );
                default -> apiCoordinator.complete(callback, GuildApiResponse.fail("unsupported_action", "Unsupported shop stock action."));
            }
        });
    }

    private boolean allowShopStockMutation(
            String guildId,
            GuildShopStockChangeEvent.Action action,
            Map<Material, Integer> materials,
            Map<GuildPotionStockKey, Integer> potions,
            String source
    ) {
        GuildShopStockChangeEvent event = new GuildShopStockChangeEvent(
                guildId, action, materials, potions, source);
        apiCoordinator.emit(event);
        if (event.isCancelled()) {
            return false;
        }
        apiCoordinator.logTrusted(
                action.name().toLowerCase() + " guild shop stock", source);
        return true;
    }

    private void completeCommittedStockChange(
            String guildId,
            GuildShopStockChangeEvent.Action action,
            String source,
            GuildService.TrustedResult<GuildService.TrustedShopStock> result,
            GuildApiCallback<GuildShopStockSnapshot> callback
    ) {
        try {
            if (result.success() && "ok".equals(result.code())) {
                GuildShopStockSnapshot snapshot = responseCoordinator.snapshot(guildId, result.value());
                Bukkit.getPluginManager().callEvent(new GuildShopStockChangedEvent(
                        guildId,
                        action,
                        snapshot.materials(),
                        snapshot.potions(),
                        source
                ));
            }
        } finally {
            apiCoordinator.complete(callback, responseCoordinator.mapStockResult(guildId, result));
        }
    }

    private void runPlayerOperation(Player player, String source, GuildApiCallback<?> callback, Runnable action) {
        apiCoordinator.runMain(callback, () -> {
            if (!apiCoordinator.validSource(source, callback) || !apiCoordinator.validPlayer(player, callback)) {
                return;
            }
            action.run();
        });
    }

    private void runPlayerMutation(
            UUID operationId,
            Player player,
            String source,
            GuildApiCallback<?> callback,
            Runnable action
    ) {
        apiCoordinator.runMain(callback, () -> {
            if (!apiCoordinator.validOperationId(operationId, callback)
                    || !apiCoordinator.validSource(source, callback)
                    || !apiCoordinator.validPlayer(player, callback)) {
                return;
            }
            action.run();
        });
    }

    private void runSourceOperation(String source, GuildApiCallback<?> callback, Runnable action) {
        apiCoordinator.runMain(callback, () -> {
            if (!apiCoordinator.validSource(source, callback)) {
                return;
            }
            action.run();
        });
    }

    private void runSourceMutation(
            UUID operationId,
            String source,
            GuildApiCallback<?> callback,
            Runnable action
    ) {
        apiCoordinator.runMain(callback, () -> {
            if (!apiCoordinator.validOperationId(operationId, callback)
                    || !apiCoordinator.validSource(source, callback)) {
                return;
            }
            action.run();
        });
    }

    private Player player(UUID uuid) {
        return Bukkit.getPlayer(uuid);
    }

    boolean wouldComplete(ActiveAssignment assignment, GuildAssignmentProgressRequest request) {
        if (assignment == null
                || request == null
                || request.type() == null
                || request.amount() <= 0
                || assignment.turnedIn()
                || assignment.complete()
                || assignment.expired(guildService.now())
                || assignment.type() != request.type()) {
            return false;
        }
        if (request.material() != null && !assignment.matches(request.material())) {
            return false;
        }
        if (request.entityType() != null && !assignment.matches(request.entityType())) {
            return false;
        }
        if (request.biome() != null && !assignment.matchesBiome(request.biome())) {
            return false;
        }
        if (!request.enchantments().isEmpty() && !assignment.matchesAnyEnchantments(request.enchantments())) {
            return false;
        }
        if (!assignment.potions().isEmpty() && !assignment.matchesPotion(request.potionType())) {
            return false;
        }
        return (long) assignment.progress() + request.amount() >= assignment.goal();
    }
}
