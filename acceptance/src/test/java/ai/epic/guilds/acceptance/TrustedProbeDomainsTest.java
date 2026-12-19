package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.api.GuildMemberSnapshot;
import ai.epic.guilds.api.GuildPotionStockKey;
import ai.epic.guilds.api.GuildShopStockSnapshot;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;

/**
 * The classifications {@link TrustedProbe} restores on: state that is one mutation from the baseline
 * and state that is the baseline. Anything else must be neither, or a run would undo what it did
 * not do. Item names are checked here too.
 */
class TrustedProbeDomainsTest {
    private static final UUID PLAYER = UUID.fromString("60000000-0000-0000-0000-000000000006");
    private static final Instant JOINED = Instant.parse("2026-11-01T00:00:00Z");
    private static final GuildPotionStockKey SWIFTNESS =
            new GuildPotionStockKey(Material.POTION, PotionType.SWIFTNESS);

    private final StockProbeDomain stone = new StockProbeDomain(null, "miner", StockItem.parse("STONE"));
    private final StockProbeDomain potion =
            new StockProbeDomain(null, "miner", StockItem.parse("POTION:SWIFTNESS"));
    private final GuildXpProbeDomain guildXp = new GuildXpProbeDomain(null, null);

    private static GuildShopStockSnapshot stock(int stones, int potions) {
        return new GuildShopStockSnapshot(
                "miner",
                Map.of(Material.SUGAR, 5, Material.STONE, stones),
                Map.of(SWIFTNESS, potions));
    }

    private static GuildMemberSnapshot member(String guildId, int xp, int level, Instant updated) {
        return new GuildMemberSnapshot(PLAYER, "Fixture", guildId, xp, level, JOINED, updated, null);
    }

    @Test
    void stockCommittedMeansExactlyOneMoreOfTheItem() {
        assertThat(stone.committed(stock(4, 2), stock(3, 2))).isTrue();
        assertThat(stone.committed(stock(5, 2), stock(3, 2))).isFalse();
        assertThat(stone.committed(stock(3, 2), stock(3, 2))).isFalse();
        assertThat(stone.committed(stock(4, 3), stock(3, 2))).isFalse();
        assertThat(potion.committed(stock(3, 3), stock(3, 2))).isTrue();
        assertThat(potion.committed(stock(4, 2), stock(3, 2))).isFalse();
    }

    @Test
    void stockUnchangedIsExact() {
        assertThat(stone.unchanged(stock(3, 2), stock(3, 2))).isTrue();
        assertThat(stone.unchanged(stock(3, 3), stock(3, 2))).isFalse();
    }

    @Test
    void anItemWithNoStockYetCountsFromZero() {
        GuildShopStockSnapshot empty = new GuildShopStockSnapshot("miner", Map.of(), Map.of());
        GuildShopStockSnapshot one = new GuildShopStockSnapshot("miner", Map.of(Material.STONE, 1), Map.of());

        assertThat(stone.committed(one, empty)).isTrue();
    }

    @Test
    void stockNearTheLimitIsRefusedForTheConflictsSakeToo() {
        assertThat(stone.refusal(stock(Integer.MAX_VALUE - 2, 0))).contains("integer limit");
        assertThat(stone.refusal(stock(Integer.MAX_VALUE - 3, 0))).isNull();
    }

    @Test
    void guildXpCommittedMeansOneMoreInsideTheSameMembership() {
        GuildMemberSnapshot baseline = member("miner", 99, 1, JOINED);

        assertThat(guildXp.committed(member("miner", 100, 2, Instant.now()), baseline)).isTrue();
        assertThat(guildXp.committed(member("miner", 101, 2, Instant.now()), baseline)).isFalse();
        assertThat(guildXp.committed(member("builder", 100, 2, Instant.now()), baseline)).isFalse();
    }

    @Test
    void guildXpUnchangedIgnoresOnlyTheChangeTimestamp() {
        GuildMemberSnapshot baseline = member("miner", 99, 1, JOINED);

        assertThat(guildXp.unchanged(member("miner", 99, 1, Instant.now()), baseline)).isTrue();
        assertThat(guildXp.unchanged(member("miner", 99, 2, JOINED), baseline)).isFalse();
        assertThat(guildXp.unchanged(member(null, 99, 1, JOINED), baseline)).isFalse();
    }

    @Test
    void guildXpRefusesANonMemberAndTheLimit() {
        assertThat(guildXp.refusal(member(null, 0, 1, JOINED))).contains("not in a guild");
        assertThat(guildXp.refusal(member("miner", Integer.MAX_VALUE - 2, 1, JOINED))).contains("integer limit");
        assertThat(guildXp.refusal(member("miner", 0, 1, JOINED))).isNull();
    }

    @Test
    void bothRestoresAreDeltasSoALateChangeSurvivesThem() {
        List<String> calls = new ArrayList<>();
        EpicAiGuildsApi recording = (EpicAiGuildsApi) Proxy.newProxyInstance(
                EpicAiGuildsApi.class.getClassLoader(),
                new Class<?>[] {EpicAiGuildsApi.class},
                (proxy, method, arguments) -> {
                    calls.add(method.getName() + " " + arguments[2]);
                    return null;
                });

        new GuildXpProbeDomain(recording, null).restore(UUID.randomUUID(), "source", ignored -> { });
        new StockProbeDomain(recording, "miner", StockItem.parse("STONE"))
                .restore(UUID.randomUUID(), "source", ignored -> { });

        assertThat(calls).containsExactly("addGuildXp -1", "removeGuildShopStock {STONE=1}");
    }

    @Test
    void itemNamesAreCaseInsensitiveAndKeepTheirKey() {
        assertThat(StockItem.parse("stone").key()).isEqualTo("STONE");
        StockItem swiftness = StockItem.parse("potion:swiftness");

        assertThat(swiftness.key()).isEqualTo("POTION:SWIFTNESS");
        assertThat(swiftness.materials(2)).isEmpty();
        assertThat(swiftness.potions(2)).containsExactly(Map.entry(SWIFTNESS, 2));
    }

    @Test
    void anUnknownPotionIsRefused() {
        assertThatThrownBy(() -> StockItem.parse("POTION:NOT_A_POTION"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
