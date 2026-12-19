package ai.epic.guilds.api;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.service.BukkitEpicAiGuildsApi;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * Checks the public {@code EpicAiGuildsApi} contract: every trusted state mutation takes a caller
 * operation id, the version (4.0) and features advertise idempotent trusted mutations, and read,
 * preference and menu signatures stay source compatible.
 */
class EpicAiGuildsApiContractTest {
    private static final Set<String> IDEMPOTENT_MUTATION_METHODS = Set.of(
            "joinGuild",
            "switchGuild",
            "leaveGuild",
            "setGuildXp",
            "addGuildXp",
            "resetGuildProgress",
            "rerollAssignments",
            "clearAssignments",
            "recordAssignmentProgress",
            "claimKit",
            "activateBoost",
            "addGuildShopStock",
            "removeGuildShopStock",
            "setGuildShopStock",
            "clearGuildShopStock",
            "clearAllGuildShopStock"
    );

    @Test
    void everyTrustedStateMutationRequiresACallerOperationId() {
        Collection<Method> mutationMethods = Arrays.stream(EpicAiGuildsApi.class.getDeclaredMethods())
                .filter(method -> IDEMPOTENT_MUTATION_METHODS.contains(method.getName()))
                .toList();

        assertThat(mutationMethods).hasSize(21);
        assertThat(mutationMethods)
                .allSatisfy(method -> assertThat(method.getParameterTypes())
                        .as(method.toGenericString())
                        .isNotEmpty()
                        .startsWith(UUID.class));
        assertThat(mutationMethods.stream().collect(Collectors.toMap(
                Method::getName,
                ignored -> 1L,
                Long::sum
        ))).containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                Map.entry("joinGuild", 1L),
                Map.entry("switchGuild", 1L),
                Map.entry("leaveGuild", 1L),
                Map.entry("setGuildXp", 2L),
                Map.entry("addGuildXp", 2L),
                Map.entry("resetGuildProgress", 2L),
                Map.entry("rerollAssignments", 2L),
                Map.entry("clearAssignments", 2L),
                Map.entry("recordAssignmentProgress", 1L),
                Map.entry("claimKit", 1L),
                Map.entry("activateBoost", 1L),
                Map.entry("addGuildShopStock", 1L),
                Map.entry("removeGuildShopStock", 1L),
                Map.entry("setGuildShopStock", 1L),
                Map.entry("clearGuildShopStock", 1L),
                Map.entry("clearAllGuildShopStock", 1L)
        ));
    }

    @Test
    void versionAndFeaturesAdvertiseIdempotentTrustedMutations() {
        EpicAiGuildsApi api = new BukkitEpicAiGuildsApi(null, null, null);

        assertThat(api.apiVersion()).isEqualTo(new GuildApiVersion(4, 0));
        assertThat(api.supportedFeatures())
                .contains(
                        GuildApiFeature.TRUSTED_MUTATION,
                        GuildApiFeature.IDEMPOTENT_TRUSTED_MUTATIONS
                );
        assertThat(java.util.Arrays.stream(EpicAiGuildsApi.class.getMethods()).map(java.lang.reflect.Method::getName))
                .as("what things are worth is EpicAI-Core's economy service, not served by Guilds")
                .doesNotContain("tradeReferenceValues");
    }

    @Test
    void readPreferenceAndMenuSignaturesRemainSourceCompatible() throws Exception {
        assertMethod("apiVersion");
        assertMethod("supportedFeatures");
        assertMethod("guilds");
        assertMethod("guild", String.class);
        assertMethod("member", UUID.class, GuildApiCallback.class);
        assertMethod("cachedMember", Player.class);
        assertMethod("assignments", UUID.class, GuildApiCallback.class);
        assertMethod("shopStock", String.class, GuildApiCallback.class);
        assertMethod("guildLeaders", GuildApiCallback.class);

        assertMethod(
                "setPassivePerk",
                Player.class,
                String.class,
                String.class,
                boolean.class,
                String.class,
                GuildApiCallback.class
        );
        assertMethod(
                "togglePassivePerk",
                Player.class,
                String.class,
                String.class,
                String.class,
                GuildApiCallback.class
        );
        assertMethod(
                "openGuildMenu",
                Player.class,
                String.class,
                GuildApiCallback.class
        );
        assertMethod(
                "openGuildShop",
                Player.class,
                String.class,
                int.class,
                String.class,
                GuildApiCallback.class
        );
        assertMethod(
                "openGuildProgression",
                Player.class,
                String.class,
                String.class,
                GuildApiCallback.class
        );

        assertMethod(
                "spawnGuildLeader",
                String.class,
                Location.class,
                String.class,
                GuildApiCallback.class
        );
        assertMethod(
                "removeGuildLeader",
                long.class,
                String.class,
                GuildApiCallback.class
        );
        assertMethod(
                "restoreGuildLeaders",
                String.class,
                GuildApiCallback.class
        );

        assertThat(new BukkitEpicAiGuildsApi(null, null, null).cachedMember(null)).isEmpty();
    }

    private void assertMethod(String name, Class<?>... parameterTypes) throws Exception {
        assertThat(EpicAiGuildsApi.class.getMethod(name, parameterTypes)).isNotNull();
    }
}
