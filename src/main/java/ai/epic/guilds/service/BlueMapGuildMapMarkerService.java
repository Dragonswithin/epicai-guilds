package ai.epic.guilds.service;

import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import com.flowpowered.math.vector.Vector3d;
import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.BlueMapWorld;
import de.bluecolored.bluemap.api.markers.MarkerSet;
import de.bluecolored.bluemap.api.markers.POIMarker;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Publishes one BlueMap marker per guild leader. Marker changes are made only on the server thread:
 * a BlueMap callback from its own thread hops over through {@link MainThreadHandoff}, and is
 * dropped once the handoff or this service has closed, because {@link #close} clears the markers.
 */
public final class BlueMapGuildMapMarkerService implements GuildMapMarkerService {
    private static final String MARKER_SET_ID = "epicai-guilds-guildmasters";
    private static final String MARKER_SET_LABEL = "Guildmasters";

    private final MainThreadHandoff mainThread;
    private final Object lock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Consumer<BlueMapAPI> enableListener = this::refreshWithApi;
    private final Consumer<BlueMapAPI> disableListener = this::clearMarkers;
    private List<LeaderRecord> leaders = List.of();
    private GuildCatalog catalog;

    public static BlueMapGuildMapMarkerService create(JavaPlugin plugin, MainThreadHandoff mainThread) {
        BlueMapGuildMapMarkerService service = new BlueMapGuildMapMarkerService(mainThread);
        BlueMapAPI.onEnable(service.enableListener);
        BlueMapAPI.onDisable(service.disableListener);
        plugin.getLogger().info("BlueMap guildmaster markers enabled.");
        return service;
    }

    private BlueMapGuildMapMarkerService(MainThreadHandoff mainThread) {
        this.mainThread = mainThread;
    }

    @Override
    public void refreshLeaders(List<LeaderRecord> leaders, GuildCatalog catalog) {
        synchronized (lock) {
            this.leaders = List.copyOf(leaders);
            this.catalog = catalog;
            BlueMapAPI.getInstance().ifPresent(this::refreshWithApi);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        BlueMapAPI.unregisterListener(enableListener);
        BlueMapAPI.unregisterListener(disableListener);
        BlueMapAPI.getInstance().ifPresent(this::clearMarkers);
    }

    private void refreshWithApi(BlueMapAPI api) {
        mainThread.executeOrElse(() -> {
            synchronized (lock) {
                refreshWithApiLocked(api);
            }
        }, () -> {
        });
    }

    private void refreshWithApiLocked(BlueMapAPI api) {
        if (closed.get()) {
            return;
        }
        clearMarkers(api);
        if (catalog == null || leaders.isEmpty()) {
            return;
        }

        Map<String, LeaderRecord> latestByGuild = latestByGuild(leaders);
        int sorting = 0;
        for (GuildDefinition guild : catalog.allGuilds()) {
            LeaderRecord leader = latestByGuild.get(guild.id());
            if (leader == null) {
                sorting++;
                continue;
            }
            Optional<BlueMapWorld> world = world(api, leader);
            if (world.isEmpty()) {
                sorting++;
                continue;
            }
            for (BlueMapMap map : world.get().getMaps()) {
                MarkerSet markerSet = map.getMarkerSets().computeIfAbsent(MARKER_SET_ID, ignored -> markerSet());
                markerSet.put(GuildMapMarkerFormatter.markerId(guild.id()), marker(guild, leader, sorting));
            }
            sorting++;
        }
    }

    private void clearMarkers(BlueMapAPI api) {
        for (BlueMapMap map : api.getMaps()) {
            map.getMarkerSets().remove(MARKER_SET_ID);
        }
    }

    private Optional<BlueMapWorld> world(BlueMapAPI api, LeaderRecord leader) {
        if (leader.worldKey() != null && !leader.worldKey().isBlank()) {
            Optional<BlueMapWorld> byKey = api.getWorld(leader.worldKey());
            if (byKey.isPresent()) {
                return byKey;
            }
        }
        if (leader.worldName() != null && !leader.worldName().isBlank()) {
            Optional<BlueMapWorld> byName = api.getWorld(leader.worldName());
            if (byName.isPresent()) {
                return byName;
            }
            World bukkitWorld = Bukkit.getWorld(leader.worldName());
            if (bukkitWorld != null) {
                return api.getWorld(bukkitWorld);
            }
        }
        return Optional.empty();
    }

    private MarkerSet markerSet() {
        MarkerSet markerSet = new MarkerSet(MARKER_SET_LABEL, true, false);
        markerSet.setSorting(10);
        return markerSet;
    }

    private POIMarker marker(GuildDefinition guild, LeaderRecord leader, int sorting) {
        POIMarker marker = new POIMarker(
                GuildMapMarkerFormatter.markerLabel(guild),
                new Vector3d(leader.x(), leader.y() + 1.5D, leader.z())
        );
        marker.setDetail(GuildMapMarkerFormatter.markerDetail(guild, leader));
        marker.setListed(true);
        marker.setSorting(sorting);
        return marker;
    }

    private Map<String, LeaderRecord> latestByGuild(List<LeaderRecord> leaders) {
        Map<String, LeaderRecord> latest = new LinkedHashMap<>();
        for (LeaderRecord leader : leaders) {
            latest.put(leader.guildId(), leader);
        }
        return latest;
    }
}
