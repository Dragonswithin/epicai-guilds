package ai.epic.guilds.tools;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.PlayerRecovery;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.service.AssignmentIssueRules;
import ai.epic.guilds.service.GuildLevelText;
import ai.epic.guilds.service.GuildsCoreContract;
import ai.epic.guilds.service.LeaderStanding;
import ai.epic.guilds.service.NoOpenAssignment;
import ai.epic.guilds.service.PlayerStanding;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.StorageException;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.bukkit.entity.Player;

/**
 * What an AI assistant can do with EpicAI Guilds, as the {@link ToolCatalog} that {@link ToolSocket}
 * serves: the questions, which are answered here, the changes of {@link GuildToolChanges} and
 * {@link MemberToolChanges}, and the commands that change something.
 *
 * <p>A question asks the owners that the menus and commands ask:
 * {@link ai.epic.guilds.service.GuildService} for the loaded configuration and a connected player's
 * state, {@link GuildRepository} for what is stored, {@code LeaderService} for the leaders and
 * {@link AssignmentIssueRules} for why a player gets no new Assignments. {@link GuildToolAnswers}
 * words the result. No question loads a player, opens a menu, sends a message, issues an Assignment
 * or touches a leader's body, and a player who is unknown to Guilds is never looked up anywhere else.
 *
 * <p>It is answered on the caller's own thread, which goes to the server thread and the storage
 * thread through {@link GuildToolLanes}. It takes one immutable snapshot from each, so an answer can
 * combine two moments that lie a few milliseconds apart.
 */
public final class GuildTools {
    private static final String PLUGIN = "EpicAI-Guilds";
    private static final int NEAREST = 10;
    static final ToolCatalog.Field GUILD =
            ToolCatalog.Field.text("guild", "The guild's ID as guilds lists it, such as miner");
    private static final ToolCatalog.Field LIMIT =
            ToolCatalog.Field.integer("limit", "How many to return", 1, 100, 25);
    private static final ToolCatalog.Field OFFSET = ToolCatalog.Field.integer("offset",
            "How many to skip: nextOffset of the last answer gives the next page", 0, 1_000_000, 0);
    private static final ToolCatalog.Field PLAYER = ToolCatalog.Field.text("player",
            "The player's UUID with dashes, or the exact name in any case. A connected player goes before a stored one");

    private final GuildToolSources sources;

    private GuildTools(GuildToolSources sources) {
        this.sources = sources;
    }

    /**
     * Builds the catalog.
     *
     * @param sources the owners that the operations go to
     * @return the catalog to serve
     */
    public static ToolCatalog catalog(GuildToolSources sources) {
        GuildTools tools = new GuildTools(sources);
        ToolCatalog.Builder catalog = ToolCatalog.of(PLUGIN, sources.version(),
                        "Guilds, their levels and leaders, and every player's guild progress and Assignments")
                .read("status", "Plugin status",
                        "Start here. The plugin's version, whether EpicAI-Core and guild storage work, the optional "
                                + "integrations, how many guilds, members and leaders there are, and which connected "
                                + "players' guild actions are paused. The answer can hold player names.",
                        ToolCatalog.Lane.WORKER, List.of(), tools::status)
                .read("guilds", "All guilds",
                        "Every guild with its ID, name, number of members, its leader's state, and shopListings: how many "
                                + "kinds of items its Guild Shop has in stock. A leader that is away is normal while no "
                                + "player is near it, and a note says when something is wrong. undefinedGuilds, when "
                                + "present, has the members and shopListings of guilds that config.yml no longer defines.",
                        ToolCatalog.Lane.WORKER, List.of(LIMIT, OFFSET), tools::guilds)
                .read("guild", "One guild",
                        "One guild: what joining costs, what each Guild Level unlocks, where its leader was placed, and its "
                                + "members, those with the most Guild XP first. limit and offset page the members. The "
                                + "answer holds player names, which are for the server's owner.",
                        ToolCatalog.Lane.WORKER,
                        List.of(GUILD, LIMIT, OFFSET),
                        tools::guild)
                .read("member", "One player",
                        "One player's guild, rank, progress to the next Guild Level, Assignment set, streak and last claim "
                                + "of each Kit, also while the player is offline. Guilds keeps only the current set, "
                                + "finished Assignments included, and deletes it when the next one is given. A streak "
                                + "goes on only from the day before, by the server's date. A Kit's cooldown runs from its "
                                + "last claim, and guild shows its length. The answer is for the server's owner.",
                        ToolCatalog.Lane.WORKER, List.of(PLAYER), tools::member)
                .read("explain_assignment", "Why no new Assignment",
                        "Why a player can or cannot take new Assignments (quests) now: every rule with the value it saw "
                                + "and what would satisfy it. Players do not choose an Assignment. The plugin draws a set, "
                                + "and with an Assignment ID the answer also says whether that one can be in it. "
                                + "Explaining starts nothing.",
                        ToolCatalog.Lane.WORKER,
                        List.of(PLAYER, ToolCatalog.Field.optionalText("assignment",
                                "An Assignment ID of the player's guild. An unknown one is refused with the nearest ones")),
                        tools::explainAssignment);
        return commands(GuildToolChanges.addTo(catalog, sources)).build();
    }

    /** The subcommands of {@code /epicaiguilds} that change something; the others only report. */
    private static ToolCatalog.Builder commands(ToolCatalog.Builder catalog) {
        return catalog
                .command("/epicaiguilds reload",
                        "Loads config.yml and messages.yml again, applies them to guilds, sidebars and map markers, and restores "
                                + "every leader. An invalid file stops it with an error, and everything stays as it was. "
                                + "ai-tools.access is read only when the server starts.")
                .command("/epicaiguilds leader spawn <guild>",
                        "In the game only: places the guild's leader where the operator stands and removes the guild's "
                                + "previous leader. Undo it by spawning the leader at the old place again.")
                .command("/epicaiguilds leader remove <id>",
                        "Removes a leader and its record. Until a new one is spawned, players cannot join or leave that "
                                + "guild, use its Guild Shop or turn Assignments in.")
                .command("/epicaiguilds shop clear",
                        "Deletes the Guild Shop stock of every guild. It cannot be limited to one guild, and it cannot be "
                                + "undone.")
                .command("/epicaiguilds progress set <player> <xp>",
                        "Sets a connected player's Guild XP, and the Guild Level that follows from it. Anything but one whole "
                                + "number from 0 up is refused. Undo it by setting the old value, which member shows "
                                + "beforehand.")
                .command("/epicaiguilds progress add <player> <xp>",
                        "Adds Guild XP to a connected player, and sets the Guild Level that follows. Anything but one whole "
                                + "number is refused, and a negative one takes Guild XP away, down to 0. Undo it with "
                                + "progress set and the old value, which member shows beforehand.")
                .command("/epicaiguilds progress reset <player>",
                        "Sets a connected player's Guild XP to 0 and Guild Level to I, and deletes their Assignment set, "
                                + "Assignment streak and Kit cooldowns. Only the Guild XP can be set back.")
                .command("/epicaiguilds assignment reroll <player>",
                        "Replaces a connected player's Assignment set with a new one at once. Progress in the old set is lost "
                                + "and cannot be restored. It is refused when the guild has no Assignment that is open at the "
                                + "player's Guild Level.")
                .command("/epicaiguilds assignment clear <player>",
                        "Deletes a connected player's Assignment set with its progress, which cannot be restored. The "
                                + "player is then due a new set, unless no Assignment of the guild is open at their Guild "
                                + "Level.")
                .command("/epicaiguilds import helguilds confirm",
                        "Copies the data of the old HELGuilds plugin into Guilds, once and for good. It is refused while a "
                                + "player is connected, after an earlier import, or when Guilds already holds progress of "
                                + "its own, and needs a server restart afterwards. Without confirm it only reports.");
    }

    private Map<String, Object> status(ToolCatalog.Input input) throws Exception {
        StoredStatus stored = null;
        String problem = null;
        try {
            stored = sources.lanes().fromStorage(StoredStatus::read);
        } catch (StorageException broken) {
            sources.log().log(Level.WARNING, "The AI tool status could not read guild storage", broken);
            problem = "Guild storage could not be read. The server log has the details.";
        } catch (ToolFailure late) {
            if (late.code() != ToolFailure.Code.BUSY) {
                throw late;
            }
            problem = late.getMessage();
        }
        List<LeaderRecord> leaders = stored == null ? List.of() : stored.leaders();
        LiveStatus live = sources.lanes().onServer(() -> liveStatus(leaders));
        GuildCatalog catalog = live.catalog();
        Map<String, Object> storage = ToolJson.object("answers", stored != null);
        if (problem != null) {
            storage.put("problem", problem);
        }
        return ToolJson.object(
                "version", sources.version(),
                "core", GuildToolAnswers.core(live.core()),
                "storage", storage,
                "integrations", live.integrations(),
                "guilds", catalog.allGuilds().size(),
                "members", stored == null ? null : stored.members(),
                "leaders", stored == null ? null : leaderStates(catalog, live.leaders()),
                "onlinePlayers", live.connected().size(),
                "onlineMembers", live.connected().stream()
                        .map(Connected::standing)
                        .filter(standing -> standing.loaded() && standing.state().hasGuild())
                        .count(),
                "pausedRecoveries", live.connected().stream()
                        .filter(player -> player.standing().pausedRecovery() != null)
                        .map(player -> ToolJson.object(
                                "uuid", player.standing().playerUuid().toString(),
                                "name", player.name(),
                                "reason", player.standing().pausedRecovery().reviewReason()))
                        .toList(),
                "assignmentsPerSet", catalog.assignmentCount(),
                "assignmentSetHours", catalog.assignmentDuration().toHours(),
                "helGuildsImported", stored == null ? null : stored.imported());
    }

    private LiveStatus liveStatus(List<LeaderRecord> leaders) {
        List<Connected> connected = sources.server().getOnlinePlayers().stream()
                .map(player -> new Connected(player.getName(), sources.guilds().standing(player.getUniqueId())))
                .toList();
        return new LiveStatus(sources.guilds().catalog(), sources.core().get(), sources.integrations().get(),
                sources.leaders().standings(leaders), connected);
    }

    /** How many configured guilds have a leader in each state. */
    private static Map<String, Object> leaderStates(GuildCatalog catalog, Map<String, LeaderStanding> leaders) {
        Map<String, Object> states = new LinkedHashMap<>();
        catalog.allGuilds().stream()
                .collect(Collectors.groupingBy(
                        guild -> GuildToolAnswers.leaderState(leaders.get(guild.id())), TreeMap::new, Collectors.counting()))
                .forEach(states::put);
        return states;
    }

    private Map<String, Object> guilds(ToolCatalog.Input input) throws Exception {
        StoredGuilds stored = sources.lanes().fromStorage(StoredGuilds::read);
        LiveGuilds live = sources.lanes().onServer(() -> liveGuilds(stored.leaders()));
        Map<String, List<PlayerGuildState>> members = stored.members().stream()
                .collect(Collectors.groupingBy(PlayerGuildState::guildId, TreeMap::new, Collectors.toList()));
        Map<String, Object> answer = GuildToolAnswers.page(
                List.copyOf(live.catalog().allGuilds()), input, "guilds", guild -> {
                    List<PlayerGuildState> ofGuild = members.getOrDefault(guild.id(), List.of());
                    return ToolJson.object(
                            "id", guild.id(),
                            "name", guild.name() + " Guild",
                            "memberTitle", guild.memberTitle(),
                            "members", ofGuild.size(),
                            "onlineMembers", ofGuild.stream().filter(live::connected).count(),
                            "shopListings", stored.shops().getOrDefault(guild.id(), 0),
                            "leader", GuildToolAnswers.leader(guild, live.leaders().get(guild.id())));
                });
        Map<String, Object> undefined = new TreeMap<>();
        Stream.concat(members.keySet().stream(), stored.shops().keySet().stream())
                .filter(guildId -> live.catalog().guild(guildId).isEmpty())
                .forEach(guildId -> undefined.put(guildId, ToolJson.object(
                        "members", members.getOrDefault(guildId, List.of()).size(),
                        "shopListings", stored.shops().getOrDefault(guildId, 0))));
        if (!undefined.isEmpty()) {
            answer.put("undefinedGuilds", undefined);
        }
        return answer;
    }

    private Map<String, Object> guild(ToolCatalog.Input input) throws Exception {
        StoredGuilds stored = sources.lanes().fromStorage(StoredGuilds::read);
        LiveGuilds live = sources.lanes().onServer(() -> liveGuilds(stored.leaders()));
        GuildDefinition guild = guild(live.catalog(), input.text("guild"));
        List<PlayerGuildState> members = stored.members().stream()
                .filter(member -> member.guildId().equals(guild.id()))
                .sorted(Comparator.comparingInt(PlayerGuildState::xp).reversed()
                        .thenComparing(PlayerGuildState::playerName, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(PlayerGuildState::playerUuid))
                .toList();
        Map<String, Object> answer = ToolJson.object(
                "id", guild.id(),
                "name", guild.name() + " Guild",
                "memberTitle", guild.memberTitle(),
                "joinCost", GuildToolAnswers.joinCost(guild),
                "leader", GuildToolAnswers.placedLeader(guild, live.leaders().get(guild.id())),
                "levels", GuildToolAnswers.levels(guild));
        answer.putAll(GuildToolAnswers.page(
                members, input, "members", member -> GuildToolAnswers.member(guild, member, live.connected(member))));
        return answer;
    }

    /** The guild a caller named, or a refusal that lists the valid IDs. */
    static GuildDefinition guild(GuildCatalog catalog, String id) throws ToolFailure {
        return catalog.guild(id).orElseThrow(() -> new ToolFailure(ToolFailure.Code.NOT_FOUND,
                "No guild has the ID " + id + ". Valid: " + String.join(", ", catalog.guilds().keySet())));
    }

    private LiveGuilds liveGuilds(List<LeaderRecord> leaders) {
        return new LiveGuilds(
                sources.guilds().catalog(),
                sources.leaders().standings(leaders),
                sources.server().getOnlinePlayers().stream().map(Player::getUniqueId).collect(Collectors.toUnmodifiableSet()));
    }

    private Map<String, Object> member(ToolCatalog.Input input) throws Exception {
        Subject subject = subject(input.text("player"));
        PlayerGuildState state = subject.state();
        Map<String, Object> answer = subject.identity();
        answer.put("guild", state.hasGuild() ? state.guildId() : null);
        if (subject.standing().pausedRecovery() != null) {
            answer.put("paused", subject.standing().pausedRecovery().reviewReason());
        }
        if (!state.hasGuild()) {
            return answer;
        }
        Optional<GuildDefinition> guild = subject.guild();
        answer.put("guildLevel", state.level());
        answer.put("rank", guild.map(known -> GuildLevelText.guildRank(known, state.level())).orElse(null));
        answer.put("guildXp", state.xp());
        answer.put("progress", guild.map(known -> GuildToolAnswers.progress(known, state)).orElse(null));
        if (guild.isEmpty()) {
            answer.put("problem", "config.yml defines no guild " + state.guildId() + ", so rank and progress are not known");
        }
        answer.put("joinedAt", GuildToolAnswers.time(state.joinedAt()));
        answer.put("assignmentSet", GuildToolAnswers.assignmentSet(subject.assignments(), subject.now()));
        answer.put("streak", GuildToolAnswers.streak(subject.streak(), subject.catalog().assignmentStreakMaxDays()));
        answer.put("kitsClaimedAt", GuildToolAnswers.kitsClaimedAt(subject.kitsClaimedAt()));
        return answer;
    }

    private Map<String, Object> explainAssignment(ToolCatalog.Input input) throws Exception {
        Subject subject = subject(input.text("player"));
        TaskDefinition wanted = wanted(subject, input.text("assignment"));
        List<AssignmentIssueRules.Rule> rules = AssignmentIssueRules.evaluate(new AssignmentIssueRules.Facts(
                subject.standing(), subject.state(), subject.assignments(), subject.reserving(), subject.catalog(),
                wanted, subject.now()));
        Map<String, Object> answer = subject.identity();
        answer.put("guild", subject.state().hasGuild() ? subject.state().guildId() : null);
        if (wanted != null) {
            answer.put("assignment", ToolJson.object("id", wanted.id(), "description", wanted.description(),
                    "opensAtGuildLevel", wanted.minLevel()));
        }
        answer.put("canTakeNow", rules.stream().allMatch(rule -> rule.verdict() == AssignmentIssueRules.Verdict.PASSED));
        answer.put("failedRules", rules.stream()
                .filter(rule -> rule.verdict() == AssignmentIssueRules.Verdict.FAILED)
                .map(AssignmentIssueRules.Rule::name)
                .toList());
        answer.put("rules", rules.stream().map(GuildToolAnswers::rule).toList());
        answer.put("howItIsGiven", howItIsGiven(subject));
        return answer;
    }

    private static String howItIsGiven(Subject subject) {
        GuildCatalog catalog = subject.catalog();
        return "Players do not choose. The plugin draws a set of " + catalog.assignmentCount()
                + " from the Assignments that are open at the player's Guild Level, for "
                + catalog.assignmentDuration().toHours() + " hours. "
                + subject.guild().flatMap(guild -> NoOpenAssignment.at(guild, subject.state().level()))
                        .map(nothing -> nothing.so("none comes now"))
                        .orElseGet(() -> GuildToolAnswers.whenASetComes(catalog, subject.standing()));
    }

    /** The Assignment a caller named, among those of the player's guild, or of every guild for a player without one. */
    private static TaskDefinition wanted(Subject subject, String id) throws ToolFailure {
        if (id == null) {
            return null;
        }
        Optional<GuildDefinition> own = subject.guild();
        Collection<GuildDefinition> among = own.isPresent() ? List.of(own.get()) : subject.catalog().allGuilds();
        Optional<TaskDefinition> found = among.stream()
                .flatMap(guild -> guild.tasks().stream())
                .filter(task -> task.id().equalsIgnoreCase(id))
                .findFirst();
        if (found.isPresent()) {
            return found.get();
        }
        if (own.isEmpty()) {
            throw new ToolFailure(ToolFailure.Code.NOT_FOUND, "No guild has an Assignment with the ID " + id);
        }
        List<String> elsewhere = subject.catalog().allGuilds().stream()
                .filter(guild -> guild.tasks().stream().anyMatch(task -> task.id().equalsIgnoreCase(id)))
                .map(GuildDefinition::id)
                .toList();
        throw new ToolFailure(ToolFailure.Code.NOT_FOUND, "The player's guild " + own.get().id() + " has no Assignment with the ID "
                + id + (elsewhere.isEmpty() ? "" : "; it belongs to " + String.join(", ", elsewhere)) + ". The nearest of its "
                + own.get().tasks().size() + ": " + String.join(", ", nearest(id, own.get().tasks())));
    }

    /** The IDs that share the most words with what was asked for. A guild has hundreds, too many to list. */
    private static List<String> nearest(String id, List<TaskDefinition> tasks) {
        List<String> words = List.of(id.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"));
        return tasks.stream()
                .map(TaskDefinition::id)
                .sorted(Comparator.<String>comparingLong(known -> words.stream().filter(known::contains).count())
                        .reversed().thenComparing(Comparator.naturalOrder()))
                .limit(NEAREST)
                .toList();
    }

    /**
     * Finds a player and everything the player's operations need. A connected player's data is the
     * copy the plugin works with; anybody else's comes from {@code guilds.db}.
     */
    private Subject subject(String player) throws Exception {
        UUID uuid = uuid(player);
        LivePlayer first = sources.lanes().onServer(() -> {
            Player connected = uuid == null ? sources.server().getPlayerExact(player) : null;
            UUID known = connected == null ? uuid : connected.getUniqueId();
            return livePlayer(known);
        });
        UUID known = first.standing() == null ? null : first.standing().playerUuid();
        Instant now = sources.clock().instant();
        StoredPlayer stored = sources.lanes().fromStorage(repository -> StoredPlayer.read(repository, known, player, now));
        if (stored.found().size() > 1) {
            throw new ToolFailure(ToolFailure.Code.INVALID_INPUT, "Several stored players last joined as " + player
                    + ". Give the UUID of one: " + stored.found().stream()
                            .map(found -> found.playerUuid().toString())
                            .collect(Collectors.joining(", ")));
        }
        if (stored.found().isEmpty() && known != null && first.standing().online()) {
            throw new ToolFailure(ToolFailure.Code.NOT_READY, "The player is connected, but Guilds has not saved their data yet. "
                    + "Ask again in a moment. When it stays so, the server log says why.");
        }
        if (stored.found().isEmpty()) {
            throw new ToolFailure(ToolFailure.Code.NOT_FOUND, "Guilds knows no player " + player
                    + ". It knows everyone who joined this server while Guilds ran, by UUID and by the name of the last "
                    + "visit.");
        }
        PlayerGuildState saved = stored.found().getFirst();
        LivePlayer live = known != null ? first : sources.lanes().onServer(() -> livePlayer(saved.playerUuid()));
        PlayerStanding standing = live.standing();
        return standing.loaded()
                ? new Subject(live.catalog(), standing, standing.state(), standing.assignments(), standing.streak(),
                        standing.kitsClaimedAt(), stored.reserving(), now)
                : new Subject(live.catalog(), standing, saved, stored.assignments(), stored.streak(),
                        stored.kitsClaimedAt(), stored.reserving(), now);
    }

    private LivePlayer livePlayer(UUID uuid) {
        return new LivePlayer(sources.guilds().catalog(), uuid == null ? null : sources.guilds().standing(uuid));
    }

    /** The UUID a caller gave, or null when it is a name. */
    static UUID uuid(String player) {
        try {
            return player.length() == 36 ? UUID.fromString(player) : null;
        } catch (IllegalArgumentException notOne) {
            return null;
        }
    }

    /** One player as an operation sees them; {@code standing} says whether the rest is live or stored. */
    private record Subject(GuildCatalog catalog, PlayerStanding standing, PlayerGuildState state,
                           List<ActiveAssignment> assignments, AssignmentStreak streak, Map<String, Instant> kitsClaimedAt,
                           PlayerRecovery reserving, Instant now) {
        Optional<GuildDefinition> guild() {
            return catalog.guild(state.guildId());
        }

        Map<String, Object> identity() {
            return ToolJson.object("uuid", state.playerUuid().toString(), "name", state.playerName(),
                    "online", standing.online(), "source", standing.loaded() ? "live" : "stored");
        }
    }

    private record LivePlayer(GuildCatalog catalog, PlayerStanding standing) {
    }

    private record StoredPlayer(List<PlayerGuildState> found, List<ActiveAssignment> assignments, AssignmentStreak streak,
                                Map<String, Instant> kitsClaimedAt, PlayerRecovery reserving) {
        static StoredPlayer read(GuildRepository repository, UUID uuid, String name, Instant now) {
            List<PlayerGuildState> found = uuid == null
                    ? repository.findPlayersNamed(name)
                    : Stream.ofNullable(repository.findPlayer(uuid)).toList();
            if (found.size() != 1) {
                return new StoredPlayer(found, List.of(), null, Map.of(), null);
            }
            PlayerGuildState state = found.getFirst();
            return new StoredPlayer(found,
                    repository.assignments(state.playerUuid()),
                    state.hasGuild() ? repository.assignmentStreak(state.playerUuid(), state.guildId(), now) : null,
                    state.hasGuild() ? repository.kitCooldowns(state.playerUuid(), state.guildId()) : Map.of(),
                    repository.reservingRecovery(state.playerUuid()).orElse(null));
        }
    }

    private record Connected(String name, PlayerStanding standing) {
    }

    private record LiveStatus(GuildCatalog catalog, GuildsCoreContract.Finding core, Map<String, String> integrations,
                              Map<String, LeaderStanding> leaders, List<Connected> connected) {
    }

    private record StoredStatus(int members, List<LeaderRecord> leaders, boolean imported) {
        static StoredStatus read(GuildRepository repository) {
            return new StoredStatus(repository.playersWithGuild().size(), repository.leaders(),
                    repository.helGuildsImportRecorded());
        }
    }

    private record LiveGuilds(GuildCatalog catalog, Map<String, LeaderStanding> leaders, Set<UUID> online) {
        boolean connected(PlayerGuildState member) {
            return online.contains(member.playerUuid());
        }
    }

    /** {@code shops} is the number of listings in each Guild Shop, by guild ID. */
    private record StoredGuilds(List<PlayerGuildState> members, List<LeaderRecord> leaders, Map<String, Integer> shops) {
        static StoredGuilds read(GuildRepository repository) {
            return new StoredGuilds(repository.playersWithGuild(), repository.leaders(), repository.shopListings().byGuild());
        }
    }
}
