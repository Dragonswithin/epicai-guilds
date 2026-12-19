package ai.epic.guilds.acceptance;

import ai.epic.guilds.acceptance.CheckpointController.Trip;
import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /guildsaccept}, the harness's operator surface. Console and RCON only, so no player
 * permission can reach it. Every reply is one {@link AcceptanceJson} line with {@code ok} and
 * either the verb's fields or {@code error} for the external test driver.
 *
 * <p>{@code snapshot}, {@code stock} and {@code probe} finish later: poll {@code result},
 * {@code status} and {@code probe result}. {@code status.restartReady} is false while a checkpoint
 * is armed or a snapshot or probe runs. A tripped checkpoint leaves it true, because a restart is
 * the next step of that case.
 *
 * <p>A probe excludes every other verb that touches the same state: it refuses to start beside an
 * arm, a trip or a snapshot, whose held player gate or bracket it would fight, and those and
 * {@code stock} refuse to start beside it. Both directions matter, because either side's evidence
 * would otherwise show the other's mutation. A run that ended unrestored holds off {@code arm} and
 * {@code stock} for the rest of the boot, and {@code snapshot} stays open so the state can be read.
 */
final class AcceptanceCommand implements CommandExecutor {
    private static final long DEFAULT_TTL_SECONDS = 300L;

    private final String bootId;
    private final String apiVersion;
    private final Clock clock;
    private final CheckpointController checkpoints;
    private final SnapshotCollector snapshots;
    private final ShopStockFixture stock;
    private final TrustedProbes probes;
    private final LeaderUseObservation useObservation;

    AcceptanceCommand(
            String bootId,
            String apiVersion,
            Clock clock,
            CheckpointController checkpoints,
            SnapshotCollector snapshots,
            ShopStockFixture stock,
            TrustedProbes probes,
            LeaderUseObservation useObservation
    ) {
        this.bootId = bootId;
        this.apiVersion = apiVersion;
        this.clock = clock;
        this.checkpoints = checkpoints;
        this.snapshots = snapshots;
        this.stock = stock;
        this.probes = probes;
        this.useObservation = useObservation;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender) && !(sender instanceof RemoteConsoleCommandSender)) {
            sender.sendMessage("guildsaccept runs from the console only.");
            return true;
        }
        Map<String, Object> reply;
        try {
            reply = dispatch(args);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            reply = new LinkedHashMap<>();
            reply.put("ok", false);
            reply.put("error", ex.getMessage());
        }
        sender.sendMessage(AcceptanceJson.line(reply));
        return true;
    }

    private Map<String, Object> dispatch(String[] args) {
        String verb = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        List<String> rest = Arrays.asList(args).subList(Math.min(1, args.length), args.length);
        return switch (verb) {
            case "status" -> status();
            case "arm" -> arm(rest);
            case "disarm" -> disarm();
            case "snapshot" -> snapshot(rest);
            case "result" -> ok(snapshots.latest());
            case "signal" -> signal(rest);
            case "usewatch" -> ok(useObservation.command(rest));
            case "stock" -> stock(rest, false);
            case "unstock" -> stock(rest, true);
            case "probe" -> probe(rest);
            default -> throw new IllegalArgumentException("unknown verb: " + verb);
        };
    }

    private Map<String, Object> status() {
        Map<String, Object> status = new LinkedHashMap<>();
        CheckpointArm arm = checkpoints.armed();
        status.put("bootId", bootId);
        status.put("api", apiVersion);
        status.put("armed", arm == null ? null : armJson(arm));
        status.put("tripped", tripJson(checkpoints.trip()));
        status.put("snapshotRunning", snapshots.running());
        status.put("snapshotSequence", snapshots.sequence());
        status.put("stock", stock.last());
        status.put("probeRunning", probes.running());
        status.put("probeSequence", probes.sequence());
        status.put("probeUnaccounted", probes.unaccounted());
        status.put("online", Bukkit.getOnlinePlayers().stream().map(Player::getName).sorted().toList());
        status.put("restartReady", arm == null && !snapshots.running() && !probes.running());
        return ok(status);
    }

    private Map<String, Object> arm(List<String> args) {
        if (args.size() < 2 || args.size() > 4) {
            throw new IllegalArgumentException("arm <checkpoint> <player-uuid> [kind] [ttl-seconds]");
        }
        refuseWhileProbing();
        refuseOnUnaccountedState();
        String kind = null;
        long ttlSeconds = DEFAULT_TTL_SECONDS;
        for (String option : args.subList(2, args.size())) {
            if (option.chars().allMatch(Character::isDigit)) {
                ttlSeconds = Long.parseLong(option);
            } else {
                kind = option;
            }
        }
        CheckpointArm arm = CheckpointArm.parse(args.get(0), args.get(1), kind, ttlSeconds, clock.instant());
        checkpoints.arm(arm);
        return ok(armJson(arm));
    }

    private Map<String, Object> disarm() {
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("disarmed", checkpoints.disarm());
        return ok(reply);
    }

    private Map<String, Object> snapshot(List<String> args) {
        if (args.isEmpty() || args.size() > 2) {
            throw new IllegalArgumentException("snapshot <player-uuid> [label]");
        }
        refuseWhileProbing();
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("sequence", snapshots.start(UUID.fromString(args.get(0)), args.size() == 2 ? args.get(1) : ""));
        return ok(reply);
    }

    /** Tells a scripted player to take its next step; see the scenarios in the runbook. */
    private Map<String, Object> signal(List<String> args) {
        if (args.size() != 2) {
            throw new IllegalArgumentException("signal <player-name> <word>");
        }
        Player player = Bukkit.getPlayerExact(args.get(0));
        if (player == null) {
            throw new IllegalArgumentException("player is not online: " + args.get(0));
        }
        player.sendMessage(Component.text("GUILDS_ACCEPT_SIGNAL " + args.get(1)));
        return ok(new LinkedHashMap<>());
    }

    private Map<String, Object> stock(List<String> args, boolean remove) {
        if (args.size() != 3) {
            throw new IllegalArgumentException("stock <guild> <material|material:potion> <amount>");
        }
        refuseWhileProbing();
        refuseOnUnaccountedState();
        refuseWhileBusy();
        if (remove) {
            stock.remove(args.get(0).toLowerCase(Locale.ROOT), args.get(1), Integer.parseInt(args.get(2)));
        } else {
            stock.add(args.get(0).toLowerCase(Locale.ROOT), args.get(1), Integer.parseInt(args.get(2)));
        }
        return ok(Map.of("operationId", stock.last().get("operationId")));
    }

    private Map<String, Object> probe(List<String> args) {
        if (args.size() == 1 && "result".equalsIgnoreCase(args.get(0))) {
            return ok(probes.latest());
        }
        long sequence;
        if (args.size() == 3 && "stock".equalsIgnoreCase(args.get(0))) {
            refuseWhileBusy();
            sequence = probes.startStock(args.get(1).toLowerCase(Locale.ROOT), args.get(2));
        } else if (args.size() == 2 && "xp".equalsIgnoreCase(args.get(0))) {
            refuseWhileBusy();
            sequence = probes.startGuildXp(UUID.fromString(args.get(1)));
        } else {
            throw new IllegalArgumentException(
                    "probe stock <guild> <material|material:potion> | probe xp <player-uuid> | probe result");
        }
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("sequence", sequence);
        return ok(reply);
    }

    private void refuseWhileProbing() {
        if (probes.running()) {
            throw new IllegalStateException("a probe is running");
        }
    }

    private void refuseOnUnaccountedState() {
        if (probes.unaccounted() != null) {
            throw new IllegalStateException("a probe did not restore on this boot: " + probes.unaccounted());
        }
    }

    private void refuseWhileBusy() {
        if (checkpoints.armed() != null || checkpoints.trip() != null) {
            throw new IllegalStateException("a checkpoint is armed or tripped on this boot");
        }
        if (snapshots.running()) {
            throw new IllegalStateException("a snapshot is running");
        }
    }

    private static Map<String, Object> ok(Map<String, Object> fields) {
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("ok", true);
        reply.putAll(fields);
        return reply;
    }

    private static Map<String, Object> armJson(CheckpointArm arm) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("checkpoint", arm.checkpoint().name());
        json.put("player", arm.player().toString());
        json.put("kind", arm.kind());
        json.put("expiresAt", arm.expiresAt().toString());
        return json;
    }

    private static Map<String, Object> tripJson(Trip trip) {
        if (trip == null) {
            return null;
        }
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("checkpoint", trip.checkpoint().name());
        json.put("player", trip.player().toString());
        json.put("operationId", trip.operationId().toString());
        json.put("kind", trip.kind());
        json.put("at", trip.at().toString());
        return json;
    }
}
