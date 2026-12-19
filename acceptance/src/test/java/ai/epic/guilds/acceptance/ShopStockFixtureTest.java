/*
 * Checks exact, correlated acceptance-fixture stock removal through the public Guilds API.
 * Cleanup never clears shared stock, repeats a pending request or reports an old callback as
 * the current operation. All calls are in-memory; no server or database is changed.
 */
package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.api.GuildShopStockSnapshot;
import ai.epic.guilds.api.GuildSnapshot;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class ShopStockFixtureTest {
    private final List<String> methods = new ArrayList<>();
    private final List<Object[]> calls = new ArrayList<>();
    private final EpicAiGuildsApi api = (EpicAiGuildsApi) Proxy.newProxyInstance(
            EpicAiGuildsApi.class.getClassLoader(), new Class<?>[] {EpicAiGuildsApi.class},
            (proxy, method, arguments) -> {
                if (method.getName().equals("guild")) {
                    return "miner".equals(arguments[0])
                            ? Optional.of(new GuildSnapshot("miner", "Mining", "Miner", null, 1,
                                    Map.of(), List.of(), List.of(), List.of()))
                            : Optional.empty();
                }
                methods.add(method.getName());
                calls.add(arguments);
                return null;
            });
    private final ShopStockFixture fixture = new ShopStockFixture(api);

    @Test
    void removesOnlyTheNamedDeltaAndWaitsForItsOwnCallback() {
        fixture.remove("miner", "COBBLESTONE", 230);

        assertThat(methods).containsExactly("removeGuildShopStock");
        Object[] call = calls.getFirst();
        assertThat(call[0]).isInstanceOf(UUID.class);
        assertThat(call[1]).isEqualTo("miner");
        assertThat(call[2]).isEqualTo(Map.of(Material.COBBLESTONE, 230));
        assertThat(call[3]).isEqualTo(Map.of());
        assertThat(fixture.last()).containsEntry("pending", true).containsEntry("action", "REMOVE")
                .containsEntry("operationId", call[0].toString());

        complete(call, GuildApiResponse.ok("ok", "removed", new GuildShopStockSnapshot("miner", Map.of(), Map.of())));

        assertThat(fixture.last()).containsEntry("pending", false).containsEntry("ok", true)
                .containsEntry("operationId", call[0].toString());
    }

    @Test
    void overlappingCleanupIsRefusedRatherThanRemovingTwice() {
        fixture.remove("miner", "COBBLESTONE", 230);

        assertThatThrownBy(() -> fixture.remove("miner", "COBBLESTONE", 230))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("still pending");
        assertThat(calls).hasSize(1);
    }

    @Test
    void everyNewRequestHasANewIdentityAndNeverReusesThePreviousOutcome() {
        fixture.add("miner", "COBBLESTONE", 230);
        complete(calls.getFirst(), GuildApiResponse.ok("ok", "added", null));
        String first = (String) fixture.last().get("operationId");

        fixture.remove("miner", "COBBLESTONE", 230);

        assertThat(fixture.last()).containsEntry("pending", true).doesNotContainKey("ok");
        assertThat(fixture.last().get("operationId")).isNotEqualTo(first);
    }

    @Test
    void rejectedRemovalStaysRejectedAndDoesNotTriggerARefundOrRetry() {
        fixture.remove("miner", "COBBLESTONE", 230);
        complete(calls.getFirst(), GuildApiResponse.fail("insufficient_stock", "refused"));

        assertThat(fixture.last()).containsEntry("pending", false).containsEntry("ok", false)
                .containsEntry("code", "insufficient_stock");
        assertThat(calls).hasSize(1);
    }

    @Test
    void badGuildOrQuantityNeverCallsAMutation() {
        assertThatThrownBy(() -> fixture.remove("missing", "COBBLESTONE", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fixture.remove("miner", "COBBLESTONE", 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fixture.remove("miner", "COBBLESTONE", -1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(calls).isEmpty();
    }

    @SuppressWarnings("unchecked")
    private static void complete(Object[] call, GuildApiResponse<GuildShopStockSnapshot> response) {
        ((GuildApiCallback<GuildShopStockSnapshot>) call[5]).complete(response);
    }
}
