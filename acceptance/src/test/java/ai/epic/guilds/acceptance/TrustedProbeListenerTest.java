package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.api.event.GuildShopPurchaseCommittedEvent;
import ai.epic.guilds.api.event.GuildShopStockChangeEvent;
import ai.epic.guilds.api.event.GuildShopStockChangedEvent;
import ai.epic.guilds.api.event.GuildXpChangeEvent;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

/**
 * Which events reach a run. Real Bukkit dispatch has no local proof, so the handlers are called
 * directly and their registration shape is checked by reflection.
 */
class TrustedProbeListenerTest {
    private static final UUID TARGET = UUID.fromString("40000000-0000-0000-0000-000000000004");
    private static final UUID OTHER = UUID.fromString("50000000-0000-0000-0000-000000000005");

    private TrustedProbe<?> running;
    private final TrustedProbeListener listener = new TrustedProbeListener(() -> running);

    private static Player player(UUID uuid, String name) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getName" -> name;
                    default -> null;
                });
    }

    private <S> void run(TrustedProbeDomain<S> domain) {
        running = new TrustedProbe<>(1L, domain, (ticks, task) -> { }, Runnable::run, ignored -> { });
    }

    private void runStock() {
        run(new StockProbeDomain(null, "miner", StockItem.parse("STONE")));
    }

    private void runGuildXp() {
        run(new GuildXpProbeDomain(null, player(TARGET, "Fixture")));
    }

    private Object foreign() {
        return running.tally().toJson().get("foreign");
    }

    private static GuildShopStockChangeEvent stockAttempt(String guildId, GuildShopStockChangeEvent.Action action) {
        return new GuildShopStockChangeEvent(guildId, action, Map.of(Material.STONE, 1), Map.of(), "elsewhere");
    }

    private static GuildXpChangeEvent xp(UUID playerUuid) {
        return new GuildXpChangeEvent(playerUuid, "Fixture", null, "miner", 1, 2, 1, 1, "elsewhere");
    }

    private static GuildShopPurchaseCommittedEvent purchase(String guildId) {
        return new GuildShopPurchaseCommittedEvent(
                UUID.randomUUID(), player(OTHER, "Buyer"), guildId, Material.STONE, null, 1,
                Material.DIAMOND, 1, "shop");
    }

    @Test
    void withNoRunEverythingIsIgnored() {
        listener.onStockAttempt(stockAttempt("miner", GuildShopStockChangeEvent.Action.ADD));
        listener.onJoin(new PlayerJoinEvent(player(OTHER, "Someone"), Component.empty()));

        assertThat(running).isNull();
    }

    @Test
    void aStockRunSeesItsGuildAndAClearOfEveryGuild() {
        runStock();

        listener.onStockAttempt(stockAttempt("builder", GuildShopStockChangeEvent.Action.ADD));
        assertThat(foreign()).isEqualTo(List.of());

        listener.onStockAttempt(stockAttempt("miner", GuildShopStockChangeEvent.Action.ADD));
        listener.onStockAttempt(stockAttempt(null, GuildShopStockChangeEvent.Action.CLEAR_ALL));
        listener.onStockCommitted(new GuildShopStockChangedEvent(
                "miner", GuildShopStockChangeEvent.Action.SET, Map.of(), Map.of(), "elsewhere"));

        assertThat(foreign()).isEqualTo(List.of(
                "an attempt from elsewhere", "an attempt from elsewhere", "a commit from elsewhere"));
    }

    @Test
    void aStockRunSeesAPurchaseInItsGuildOnly() {
        runStock();

        listener.onPurchase(purchase("builder"));
        assertThat(foreign()).isEqualTo(List.of());

        listener.onPurchase(purchase("miner"));
        assertThat(foreign()).isEqualTo(List.of("a Guild Shop purchase committed"));
    }

    @Test
    void aStockRunIgnoresGuildXp() {
        runStock();

        listener.onGuildXpAttempt(xp(TARGET));

        assertThat(foreign()).isEqualTo(List.of());
    }

    @Test
    void aGuildXpRunSeesItsPlayerOnlyAndIgnoresStock() {
        runGuildXp();

        listener.onGuildXpAttempt(xp(OTHER));
        listener.onStockAttempt(stockAttempt("miner", GuildShopStockChangeEvent.Action.ADD));
        assertThat(foreign()).isEqualTo(List.of());

        listener.onGuildXpAttempt(xp(TARGET));
        assertThat(foreign()).isEqualTo(List.of("an attempt from elsewhere"));
    }

    @Test
    void anyJoinAndTheTargetsQuitAreReported() {
        runGuildXp();

        listener.onQuit(new PlayerQuitEvent(
                player(OTHER, "Someone"), Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        assertThat(foreign()).isEqualTo(List.of());

        listener.onJoin(new PlayerJoinEvent(player(OTHER, "Someone"), Component.empty()));
        listener.onQuit(new PlayerQuitEvent(
                player(TARGET, "Fixture"), Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        assertThat(foreign()).isEqualTo(List.of("a player joined: Someone", "the target player left"));
    }

    @Test
    void everyHandlerOnlyMonitors() {
        List<Method> handlers = Arrays.stream(TrustedProbeListener.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()))
                .toList();

        assertThat(handlers).hasSize(6).allSatisfy(method -> {
            assertThat(method.getAnnotation(EventHandler.class)).isNotNull();
            assertThat(method.getAnnotation(EventHandler.class).priority()).isEqualTo(EventPriority.MONITOR);
        });
    }
}
