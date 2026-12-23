package ai.epic.guilds.tools;

import ai.epic.guilds.config.ConfigLoadException;
import ai.epic.guilds.config.PreparedReload;
import ai.epic.guilds.config.SettingChange;
import ai.epic.guilds.config.SettingsFiles;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.GuildShopClearResult;
import ai.epic.guilds.domain.GuildShopListings;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.LeaderRoster;
import ai.epic.guilds.service.LeaderService;
import ai.epic.guilds.service.LeaderStanding;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * The changes that an AI assistant can make to the guilds while the server's owner gives full access:
 * loading the settings files again, clearing the Guild Shops, and placing and removing guild
 * leaders. {@link MemberToolChanges} has those to one player. {@link GuildTools} offers them all, and
 * {@link ToolPlans} has each one planned before it is made.
 *
 * <p>The owner that the administrator's command uses decides and acts here too: the lifecycle's
 * reload, {@link GuildService} and {@link LeaderService}. This class asks first what they would do,
 * words it, and reads the result back. A plan is permanent when nobody can bring back what goes: a
 * Guild Shop's stock, or old settings that the plan is too short to name.
 *
 * <p>Everything runs on the server thread and from memory, which holds what storage has confirmed.
 * Only the shops' stock is not in memory, and {@link GuildToolLanes#shopListings} has it counted
 * beforehand. Storage and EpicAI-Core mostly finish after the tick. Then {@code after} holds the
 * state as it still is and what is under way, and the server log says how it ended.
 */
final class GuildToolChanges {
    /** Who changed a leader, for the plugins that listen to {@code GuildLeaderChangeEvent}. */
    private static final String SOURCE = "ai-tools";
    /** How many settings a plan names. It only counts any others, so their old values are lost. */
    private static final int NAMED = 100;
    /**
     * What goes with a leader. A plan cannot list the settings: EpicAI-Core tells only some of them, and
     * most of those only while the leader has a body.
     */
    private static final String GOES_AWAY = " goes away, and with it whatever an operator set on it in EpicAI-Core, such as that "
            + "nobody can possess it. A player who possesses it is let go.";

    private final GuildToolSources sources;
    private final GuildToolActions actions;

    private GuildToolChanges(GuildToolSources sources, GuildToolActions actions) {
        this.sources = sources;
        this.actions = actions;
    }

    /** Adds these changes, and those of {@link MemberToolChanges}, to the catalog. */
    static ToolCatalog.Builder addTo(ToolCatalog.Builder catalog, GuildToolSources sources) {
        GuildToolActions actions = new GuildToolActions(sources);
        GuildToolChanges changes = new GuildToolChanges(sources, actions);
        catalog
                .change("reload_config", "Load the settings again",
                        "Loads config.yml and messages.yml again, as /epicaiguilds reload does, for everyone at once. The "
                                + "plan names each value that changes, up to " + NAMED + ". A file that the plugin cannot use "
                                + "is refused with the reason, and so is a reload that would change nothing. "
                                + "ai-tools.access is read only when the server starts.",
                        List.of(), changes::reloadConfig)
                .change("clear_shops", "Clear all Guild Shops",
                        "Deletes everything that the Guild Shops of all guilds have in stock, as /epicaiguilds shop clear does. "
                                + "Nothing brings it back. The plan counts each shop's listings, which are the kinds of items in "
                                + "stock, and not how many there are of each. When a shop has more or fewer listings by the time "
                                + "the plan is applied, nothing is deleted. "
                                + "Deleting ends after the answer, and shopListings in guilds shows the result.",
                        List.of(), changes::clearShops)
                .change("place_leader", "Place a guild's leader",
                        "Places a guild's leader where a connected player stands, looking the way the player looks, and "
                                + "removes the leader that the guild had. The player has to stay on that block until the "
                                + "plan is applied. The plan tells where the player stands, which is for the server's owner. "
                                + "EpicAI-Core places the leader after the answer: guild shows the new one, and when there "
                                + "was no safe place, the old one stays and the server log says why.",
                        List.of(GuildTools.GUILD, GuildToolActions.CONNECTED), changes::placeLeader)
                .change("remove_leader", "Remove a guild's leader",
                        "Removes a guild's leader. Its record is deleted a moment after the answer, and guild then shows "
                                + "that the guild has none.",
                        List.of(ToolCatalog.Field.integer("leader", "The leader's ID, as guilds and guild show it",
                                1, Integer.MAX_VALUE, 1).mandatory()),
                        changes::removeLeader);
        return MemberToolChanges.addTo(catalog, sources, actions);
    }

    private ToolCatalog.Change reloadConfig(ToolCatalog.Input input) throws ToolFailure {
        PreparedReload reload;
        try {
            reload = sources.reload().get();
        } catch (ConfigLoadException invalid) {
            throw GuildToolActions.refused("Nothing was loaded, and the plugin runs on with the settings it has. "
                    + invalid.getMessage());
        }
        List<SettingChange> changes = reload.changes();
        if (changes.isEmpty()) {
            throw GuildToolActions.refused("config.yml and messages.yml hold the values that are loaded already. Their version "
                    + "numbers and ai-tools.access count only when the server starts. /epicaiguilds reload also restores the "
                    + "leaders and takes EpicAI-Core's present item values, without a change in the files.");
        }
        List<SettingChange> named = changes.subList(0, Math.min(NAMED, changes.size()));
        SettingsFiles loaded = sources.settings().get();
        ToolCatalog.Action load = () -> {
            reload.make().run();
            SettingsFiles now = sources.settings().get();
            if (!loaded.changesTo(now).equals(changes)) {
                throw new IllegalStateException("The loaded settings are not the ones of the files");
            }
            return now.valuesAt(named);
        };
        String effect = reloadEffect(changes, named);
        return named.size() < changes.size()
                ? ToolCatalog.Change.permanent(effect, loaded.valuesAt(named), load)
                : new ToolCatalog.Change(effect, loaded.valuesAt(named),
                        "Put the old values back into the files, take out what was not set, and load them again.", load);
    }

    private static String reloadEffect(List<SettingChange> changes, List<SettingChange> named) {
        StringBuilder effect = new StringBuilder("The plugin loads ")
                .append(changes.size() == 1 ? "1 changed setting" : changes.size() + " changed settings").append(": ")
                .append(named.stream()
                        .map(change -> change.file() + " " + change.path() + " " + difference(change.from(), change.to()))
                        .collect(Collectors.joining("; ")));
        if (changes.size() > named.size()) {
            effect.append("; and ").append(changes.size() - named.size())
                    .append(" more, whose old values are lost unless somebody has a copy of the old files (check value ")
                    .append(Integer.toHexString(changes.hashCode())).append(')');
        }
        effect.append(". It applies to everyone at once. ");
        if (changes.stream().anyMatch(change -> change.path().startsWith("level-thresholds."))) {
            effect.append("Every member's Guild Level is worked out again from their Guild XP. ");
        }
        return effect.append("As at every start, the leaders are restored, and join costs and delivery Assignments take "
                + "EpicAI-Core's present item values.").toString();
    }

    /** What is different between two values. Of a list, which can be long, it names only the entries that go or come. */
    private static String difference(Object from, Object to) {
        if (!(from instanceof List<?> old) || !(to instanceof List<?> next)) {
            return "from " + setting(from) + " to " + setting(to);
        }
        String gone = entriesOnlyIn(old, next);
        String added = entriesOnlyIn(next, old);
        return gone.isEmpty() && added.isEmpty() ? "in another order"
                : Stream.of(gone.isEmpty() ? "" : "without " + gone, added.isEmpty() ? "" : "with " + added)
                        .filter(part -> !part.isEmpty()).collect(Collectors.joining(" and "));
    }

    private static String entriesOnlyIn(List<?> list, List<?> other) {
        List<Object> only = new ArrayList<>(list);
        other.forEach(only::remove);
        return only.stream().map(GuildToolChanges::setting).collect(Collectors.joining(", "));
    }

    private static String setting(Object value) {
        return value == null ? "(not set)" : ToolJson.write(value);
    }

    private ToolCatalog.Change clearShops(ToolCatalog.Input input) throws Exception {
        GuildShopListings shops = sources.lanes().shopListings();
        if (shops.clearRefusal() != null) {
            throw GuildToolActions.refused(shops.clearRefusal());
        }
        if (shops.total() == 0) {
            throw GuildToolActions.refused("No Guild Shop has anything in stock, so there is nothing to clear.");
        }
        GuildCatalog catalog = sources.guilds().catalog();
        String effect = "Every Guild Shop is empty until join costs and delivered Assignment items stock it again, and nobody is "
                + "told. Deleted for good, with all that is in stock of each: "
                + shops.byGuild().entrySet().stream()
                        .map(shop -> (shop.getValue() == 1 ? "1 listing" : shop.getValue() + " listings") + " of the "
                                + catalog.guild(shop.getKey()).map(guild -> guild.name() + " Guild")
                                        .orElse("guild " + shop.getKey() + ", which config.yml does not define"))
                        .collect(Collectors.joining(", ")) + ".";
        return ToolCatalog.Change.permanent(effect, inStock(shops, count -> ToolJson.object("listings", count)), () -> {
            AtomicReference<GuildShopClearResult> deleted = new AtomicReference<>();
            actions.make("Clearing the Guild Shops for an AI assistant", () -> shops,
                    answer -> sources.guilds().adminClearAllShopStock(shops, result -> {
                        deleted.set(result.value());
                        answer.accept(result.success(), result.success()
                                ? shops.total() + " listings were deleted." : result.message());
                    }));
            if (deleted.get() == null) {
                return inStock(shops, count -> ToolJson.object("listings", count, "underWay", "being cleared"));
            }
            if (deleted.get().totalRows() < shops.total()) {
                throw new IllegalStateException("Only " + deleted.get().totalRows() + " listings were deleted");
            }
            return inStock(shops, count -> ToolJson.object("listings", 0));
        });
    }

    private static Map<String, Object> inStock(GuildShopListings shops, Function<Integer, Map<String, Object>> shown) {
        Map<String, Object> answer = new TreeMap<>();
        shops.byGuild().forEach((guildId, count) -> answer.put(guildId, shown.apply(count)));
        return answer;
    }

    private ToolCatalog.Change placeLeader(ToolCatalog.Input input) throws ToolFailure {
        GuildDefinition guild = GuildTools.guild(sources.guilds().catalog(), input.text("guild"));
        Player player = actions.connected(input.text("player"));
        LeaderRecord old = freeLeaders(guild.id()).ofGuild(guild.id()).orElse(null);
        Location place = player.getLocation();
        String effect = "The leader of the " + guild.name() + " Guild stands where " + player.getName() + " stands now, on the block "
                + place.getBlockX() + ", " + place.getBlockY() + ", " + place.getBlockZ() + " in " + place.getWorld().getName()
                + ", or on the nearest safe one. "
                + (old == null ? "The guild has no leader yet." : "Leader #" + old.id() + " at " + place(old) + GOES_AWAY);
        return new ToolCatalog.Change(effect, ToolJson.object(guild.id(), leader(old)),
                old == null ? "Remove the new leader: guild shows its ID."
                        : "Place the leader again with a player who stands where the old one was. " + standAt(old),
                () -> {
                    actions.make("Placing the leader of the guild " + guild.id() + " for an AI assistant",
                            () -> standing(guild.id()),
                            answer -> sources.leaders().spawnLeaderAsync(guild.id(), place, SOURCE,
                                    result -> answer.accept(result.success(),
                                            result.success() ? "It is leader #" + result.id() + "." : result.message())));
                    return ToolJson.object(guild.id(), leaderNow(guild.id(), old));
                });
    }

    private ToolCatalog.Change removeLeader(ToolCatalog.Input input) throws ToolFailure {
        int id = input.integer("leader");
        LeaderRoster leaders = knownLeaders();
        LeaderRecord leader = leaders.leader(id).orElse(null);
        if (leader == null) {
            throw new ToolFailure(ToolFailure.Code.NOT_FOUND, "No leader has the ID " + id + ". " + (leaders.leaders().isEmpty()
                    ? "No guild has a leader."
                    : "There are " + leaders.leaders().stream()
                            .map(known -> "#" + known.id() + " " + known.guildId())
                            .collect(Collectors.joining(", ")) + "."));
        }
        freeLeaders(leader.guildId());
        GuildDefinition guild = sources.guilds().catalog().guild(leader.guildId()).orElse(null);
        String effect = guild == null
                ? "Leader #" + id + " of the guild " + leader.guildId() + ", which config.yml does not define, at " + place(leader)
                        + GOES_AWAY
                : "Leader #" + id + " of the " + guild.name() + " Guild at " + place(leader) + GOES_AWAY + " Until another one is "
                        + "placed, players cannot join or leave that guild, use its Guild Shop or turn Assignments in.";
        return new ToolCatalog.Change(effect, ToolJson.object(leader.guildId(), leader(leader)),
                (guild == null ? "Define the guild in config.yml again and load the settings. Then place" : "Place")
                        + " a leader for the guild again, with a player who stands where this one was. " + standAt(leader),
                () -> {
                    actions.make("Removing leader #" + id + " for an AI assistant",
                            () -> standing(leader.guildId()),
                            answer -> sources.leaders().removeLeaderDetailedAsync(id, SOURCE,
                                    result -> answer.accept(result.success(), result.message())));
                    return ToolJson.object(leader.guildId(), leaderNow(leader.guildId(), leader));
                });
    }

    private LeaderRoster knownLeaders() throws ToolFailure {
        LeaderRoster leaders = sources.leaders().roster();
        if (!leaders.known()) {
            throw new ToolFailure(ToolFailure.Code.NOT_READY, "The guild leaders have not been read from storage yet. Try again "
                    + "in a moment. When it stays so, the server log says why.");
        }
        return leaders;
    }

    /** The leaders, when nothing is being done to this guild's one. */
    private LeaderRoster freeLeaders(String guildId) throws ToolFailure {
        LeaderRoster leaders = knownLeaders();
        LeaderRoster.Work underWay = leaders.underWay(guildId).orElse(null);
        if (underWay != null) {
            throw GuildToolActions.refused(underWay.refusal(guildId) + " Try again in a moment.");
        }
        return leaders;
    }

    private static Map<String, Object> leader(LeaderRecord leader) {
        return leader == null ? ToolJson.object("id", null)
                : ToolJson.object("id", leader.id(), "world", leader.worldName(), "x", leader.x(), "y", leader.y(), "z", leader.z(),
                        "yaw", leader.yaw(), "pitch", leader.pitch(), "placedAt", GuildToolAnswers.time(leader.createdAt()));
    }

    /** The guild's leader as the plugin has it now, with what is still being done to it. */
    private Map<String, Object> leaderNow(String guildId, LeaderRecord old) {
        LeaderRoster leaders = sources.leaders().roster();
        LeaderRecord now = leaders.ofGuild(guildId).orElse(null);
        Map<String, Object> answer = leader(now);
        leaders.underWay(guildId).ifPresentOrElse(work -> answer.put("underWay", switch (work) {
            case PLACING -> "a new leader is being placed";
            case REMOVING -> "being removed";
        }), () -> {
            if (now == null ? old == null : old != null && now.id() == old.id()) {
                throw new IllegalStateException("Nothing is being done to the guild's leader");
            }
        });
        return answer;
    }

    private Map<String, LeaderStanding> standing(String guildId) {
        LeaderService leaders = sources.leaders();
        return leaders.standings(leaders.roster().ofGuild(guildId).stream().toList());
    }

    /** Where a leader was placed, for a person to read. The plan's {@code before} has the exact place. */
    private static String place(LeaderRecord leader) {
        return rounded(leader.x()) + ", " + rounded(leader.y()) + ", " + rounded(leader.z()) + " in " + leader.worldName();
    }

    private static double rounded(double value) {
        return Math.round(value * 100) / 100D;
    }

    /** What brings a leader back to where it was, as closely as a player can stand. */
    private String standAt(LeaderRecord leader) {
        return "That is " + place(leader) + ", looking to yaw " + rounded(leader.yaw()) + " and pitch " + rounded(leader.pitch()) + "."
                + (sources.server().getWorld(leader.worldName()) == null ? " That world is not loaded now." : "")
                + " A leader placed again has a new ID, and the name, look and equipment that config.yml gives it. What an "
                + "operator set on the old one in EpicAI-Core has to be set again.";
    }
}
