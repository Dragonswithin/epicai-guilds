package ai.epic.guilds.service;

import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.service.GuildService.TrustedResult;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Runs {@link GuildService} and {@link HelGuildsImportService} storage work on the single storage
 * thread (or inline without an {@link AsyncGuildRepository}) and brings each completion back to the
 * server thread through {@link MainThreadHandoff}. An {@code onMain} completion that outlives the
 * handoff takes its failure path on the calling thread, which may be the storage thread, so its
 * failure lambda must not need the server thread. A {@code runMain} completion follows
 * {@link MainThreadHandoff#execute}. The durable receipt, if any, stays for fresh-join recovery.
 */
final class GuildStorageCoordinator {
    private final JavaPlugin plugin;
    private final GuildRepository repository;
    private final AsyncGuildRepository asyncRepository;
    private final MainThreadHandoff mainThread;

    GuildStorageCoordinator(
            JavaPlugin plugin,
            GuildRepository repository,
            AsyncGuildRepository asyncRepository,
            MainThreadHandoff mainThread
    ) {
        this.plugin = plugin;
        this.repository = repository;
        this.asyncRepository = asyncRepository;
        this.mainThread = mainThread;
    }

    CompletableFuture<Void> runStorage(Consumer<GuildRepository> action) {
        if (!asyncMode()) {
            try {
                action.accept(repository);
                return CompletableFuture.completedFuture(null);
            } catch (RuntimeException ex) {
                return CompletableFuture.failedFuture(ex);
            }
        }
        CompletableFuture<Void> future = asyncRepository.run(action);
        future.whenComplete((ignored, throwable) -> {
            if (throwable != null) {
                logFailure("run guild storage operation", throwable);
            }
        });
        return future;
    }

    <T> CompletableFuture<T> supplyStorage(Function<GuildRepository, T> action) {
        if (!asyncMode()) {
            try {
                return CompletableFuture.completedFuture(action.apply(repository));
            } catch (RuntimeException ex) {
                return CompletableFuture.failedFuture(ex);
            }
        }
        return asyncRepository.supply(action);
    }

    <T> void onMain(CompletableFuture<T> future, String operation, Consumer<T> success) {
        onMain(future, operation, success, () -> {
        });
    }

    <T> void onMain(CompletableFuture<T> future, String operation, Consumer<T> success, Runnable failure) {
        future.whenComplete((value, throwable) -> runMain(() -> {
            if (throwable != null) {
                logFailure(operation, throwable);
                failure.run();
                return;
            }
            success.accept(value);
        }, () -> {
            logFailure(operation + " before shutdown", new IllegalStateException("storage completion outlived shutdown"));
            failure.run();
        }));
    }

    <T, R> void onMainTrusted(
            CompletableFuture<T> future,
            String operation,
            Consumer<T> success,
            Consumer<TrustedResult<R>> failure
    ) {
        onMain(future, operation, success, () ->
                failure.accept(TrustedResult.fail("storage_error", "Could not " + operation + ".")));
    }

    void runMain(Runnable action) {
        if (!asyncMode()) {
            action.run();
            return;
        }
        mainThread.execute(action);
    }

    private void runMain(Runnable action, Runnable whenClosed) {
        if (!asyncMode()) {
            action.run();
            return;
        }
        mainThread.executeOrElse(action, whenClosed);
    }

    boolean asyncMode() {
        return asyncRepository != null;
    }

    void logFailure(String operation, Throwable throwable) {
        Throwable cause = throwable instanceof java.util.concurrent.CompletionException && throwable.getCause() != null
                ? throwable.getCause()
                : throwable;
        if (plugin != null) {
            plugin.getLogger().log(Level.SEVERE, "Could not " + operation, cause);
        }
    }
}
