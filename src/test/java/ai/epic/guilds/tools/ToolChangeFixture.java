package ai.epic.guilds.tools;

import static ai.epic.guilds.tools.ToolAnswers.inner;
import static ai.epic.guilds.tools.ToolAnswers.through;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ai.epic.guilds.EpicAiGuildsConfiguration;
import ai.epic.guilds.RecordedLog;
import ai.epic.guilds.config.PreparedReload;
import ai.epic.guilds.economy.TestEconomy;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.GuildsCoreContract;
import ai.epic.guilds.service.LeaderService;
import ai.epic.guilds.service.RunningGuilds;
import ai.epic.guilds.storage.GuildRepository;
import java.io.File;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the tests of the changes have in common: a {@link RunningGuilds} with the installed settings
 * files of a real {@link EpicAiGuildsConfiguration}, and a caller with full access, who plans and
 * applies a change and asks questions as {@link ToolSocket} has it done for an assistant. A change
 * comes to the server thread by {@link GuildToolLanes#changes}. A test class that extends this holds
 * the {@code bukkit-server-singleton} resource lock.
 */
abstract class ToolChangeFixture {
    static final String NOT_CONNECTED = "This works only with a connected player, as the command does.";

    @TempDir
    File folder;

    final RecordedLog log = new RecordedLog();
    RunningGuilds running;
    EpicAiGuildsConfiguration configuration;
    ToolCatalog tools;
    private final ToolPlans plans = new ToolPlans(Duration.ofMinutes(10), log.logger());
    private GuildToolLanes lanes;
    private CountDownLatch held = new CountDownLatch(0);

    @BeforeEach
    void start() throws Exception {
        running = RunningGuilds.open(folder);
        configuration = new EpicAiGuildsConfiguration(folder.toPath(),
                name -> getClass().getResourceAsStream("/" + name), log.logger(), running.clock());
        configuration.initialize();
        configuration.load(TestEconomy.seedEconomy());
        lanes = new GuildToolLanes(running.scheduler(), running.storage());
        tools = catalog(running.guilds(), running.leaders());
    }

    @AfterEach
    void stop() throws Exception {
        assertThat(running.trespasses()).as("live state is touched on the server thread only").isEmpty();
        running.close();
    }

    ToolCatalog catalog(GuildService guilds, LeaderService leaders) {
        return GuildTools.catalog(new GuildToolSources("1.2.3", guilds, leaders, running.bukkit(),
                () -> new GuildsCoreContract.Finding(null, "3.53", null), Map::of, configuration::loaded, this::prepareReload,
                lanes, running.clock(), log.logger()));
    }

    /** As the plugin's lifecycle prepares a reload, with the owners that exist here. */
    private PreparedReload prepareReload() {
        return configuration.prepareReload(TestEconomy.seedEconomy(), catalog -> {
            running.guilds().setCatalog(catalog);
            running.leaders().setCatalog(catalog);
            running.leaders().restoreLeaders();
        });
    }

    /** A connected member of the Mining Guild without the Assignment Sidebar, which would give Assignments at once. */
    Player joinMember(String name, int xp) throws Exception {
        UUID uuid = running.member(name, "miner", xp);
        running.repository().setTaskScoreboardPreference(uuid, false, RunningGuilds.START);
        return running.join(uuid, name);
    }

    Map<String, Object> read(String operation, Object... input) throws Exception {
        return through(tools.prepare(operation, ToolJson.object(input), ToolAccess.FULL).read());
    }

    Map<String, Object> plan(String operation, Object... input) throws Exception {
        ToolCatalog.Call call = tools.prepare(operation, ToolJson.object(input), ToolAccess.FULL);
        return change(() -> plans.propose(call));
    }

    /** Repeats the planned call and applies it, as a caller does. */
    Map<String, Object> apply(Map<String, Object> plan) throws Exception {
        return change(() -> applied(plan, false));
    }

    /** As {@link #apply}, with the agreement that a permanent plan needs. */
    Map<String, Object> applyForGood(Map<String, Object> plan) throws Exception {
        return change(() -> applied(plan, true));
    }

    /** As {@link #apply}, with the agreement that the plan needs, while the change cannot end within the tick. */
    Map<String, Object> applyWhileStorageIsBusy(Map<String, Object> plan) throws Exception {
        return applyWhileStorageDoes(repository -> { }, plan);
    }

    /** As {@link #applyWhileStorageIsBusy}, with this work queued in storage before that of the change. */
    Map<String, Object> applyWhileStorageDoes(Consumer<GuildRepository> work, Map<String, Object> plan) throws Exception {
        AtomicReference<CountDownLatch> release = new AtomicReference<>(new CountDownLatch(0));
        try {
            return change(() -> {
                release.set(running.holdStorage());
                running.storage().run(work);
                return applied(plan, (Boolean) plan.get("permanent"));
            });
        } finally {
            release.get().countDown();
        }
    }

    ToolFailure refused(String operation, Object... input) {
        return catchThrowableOfType(ToolFailure.class, () -> plan(operation, input));
    }

    ToolFailure refusedToApply(Map<String, Object> plan) {
        return catchThrowableOfType(ToolFailure.class, () -> apply(plan));
    }

    /**
     * Keeps storage busy until the latch is released, so that what a test starts now is still under way
     * when it asks for a change. The Guild Shops cannot be counted meanwhile.
     */
    CountDownLatch holdStorage() {
        held = running.holdStorage();
        return held;
    }

    private Map<String, Object> applied(Map<String, Object> plan, boolean permanent) throws Exception {
        return plans.apply((String) plan.get("plan"),
                tools.prepare((String) plan.get("operation"), inner(plan, "input"), ToolAccess.FULL), permanent);
    }

    /** Runs something in a change's place and hands back the answer as the caller reads it. */
    private Map<String, Object> change(Callable<Map<String, Object>> work) throws Exception {
        if (held.getCount() > 0) {
            return through(running.onServer(work));
        }
        FutureTask<Map<String, Object>> task = new FutureTask<>(work);
        lanes.changes().execute(task);
        try {
            return through(task.get(10, TimeUnit.SECONDS));
        } catch (ExecutionException broken) {
            if (broken.getCause() instanceof Exception failure) {
                throw failure;
            }
            throw broken;
        }
    }
}
