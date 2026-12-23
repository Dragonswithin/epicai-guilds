package ai.epic.guilds.service;

import ai.epic.core.api.ApiVersion;
import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.PluginKey;
import ai.epic.core.api.actor.OwnerKey;
import ai.epic.core.api.capability.ActorCapability;
import java.util.EnumSet;
import java.util.Set;
import org.bukkit.Server;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * What the whole of EpicAI Guilds requires of EpicAI-Core, and how it names itself to Core.
 *
 * <p>Two parts of the plugin stand on Core: the guild leaders, whose bodies Core carries, and the
 * shops, Assignments and join costs, which take what an item is worth from Core's economy service
 * ({@code EpicAiCoreApi.economy()}, since API 2.120); and at enable Guilds asks which worlds were
 * replaced ({@code EpicAiCoreApi.worlds()}, API 3.11) to clear what was bound to them. {@link #require} is the plugin's first act at enable,
 * before configuration or storage. Guildmasters require the 3.25 consumed-use contract; Guilds runs only on the Core API generation it was built and
 * verified against ({@link #REQUIRED_API} or a later minor of the same major) and only when Core's
 * platform advertises the mechanisms the leaders use. A failure disables the whole plugin with the
 * message {@link #validationFailure} gives. Move {@link #REQUIRED_API} forward whenever Guilds is
 * rebuilt against and starts to use a newer Core.
 *
 * <p>Guilds submits every Core request as {@link #PLUGIN_KEY}, reports its shop sales under it, and
 * owns each guild leader under {@link #ownerKey(long)} in the same namespace, the pairing Core
 * requires before it grants lifecycle ownership.
 *
 * <p>Pure JDK and {@code ai.epic.core.api}, except that {@link #find} and {@link #require} read
 * Bukkit's service manager for Core's registration.
 */
public final class GuildsCoreContract {
    /** The submitting-plugin key and owner namespace of every Guilds request. */
    public static final PluginKey PLUGIN_KEY = new PluginKey("epicai-guilds");
    /** The Core API generation Guilds compiles and is verified against. */
    public static final ApiVersion REQUIRED_API = new ApiVersion(3, 25);
    /**
     * Platform mechanisms the leaders depend on: roaming walks ({@code LOCAL_NAVIGATION}) and
     * facing a player with the guild menu open ({@code LOOK}).
     */
    static final Set<ActorCapability> REQUIRED_CAPABILITIES = Set.copyOf(EnumSet.of(
            ActorCapability.LOCAL_NAVIGATION,
            ActorCapability.LOOK
    ));

    private GuildsCoreContract() {
    }

    /**
     * What stands behind {@link #require}: the Core that is registered now and whether it will do.
     *
     * @param api Core's API service, or null when Core registered none
     * @param version the API version Core reports as major and minor, or null
     * @param failure why Guilds cannot run on it, or null when it can
     */
    public record Finding(EpicAiCoreApi api, String version, String failure) {
    }

    /**
     * Looks up Core's service and checks it against this contract, without failing.
     *
     * @param server the running server, whose service manager holds Core's registration
     * @return what was found
     */
    public static Finding find(Server server) {
        RegisteredServiceProvider<EpicAiCoreApi> registration = server.getServicesManager()
                .getRegistration(EpicAiCoreApi.class);
        if (registration == null || registration.getProvider() == null) {
            return new Finding(null, null, "EpicAI-Core did not register its EpicAiCoreApi service");
        }
        EpicAiCoreApi api = registration.getProvider();
        ApiVersion version = api.apiVersion();
        return new Finding(
                api,
                version == null ? null : version.major() + "." + version.minor(),
                validationFailure(version, api.capabilities().platformCapabilities())
        );
    }

    /**
     * Resolves Core's service and checks it against this contract.
     *
     * @param server the running server, whose service manager holds Core's registration
     * @return Core's API service
     * @throws IllegalStateException when Core registered no service or does not meet the contract;
     *     the plugin's enable path disables the plugin with this message
     */
    public static EpicAiCoreApi require(Server server) {
        Finding found = find(server);
        if (found.failure() != null) {
            throw new IllegalStateException(found.failure());
        }
        return found.api();
    }

    /** The Core API generations Guilds runs on, in words. */
    public static String requiredVersions() {
        return REQUIRED_API.major() + "." + REQUIRED_API.minor() + " or a later " + REQUIRED_API.major() + ".x";
    }

    /**
     * The stable owner key of one guild-leader record.
     *
     * @param leaderId the positive leader-record id from storage
     * @return {@code epicai-guilds:guild-leader/<leaderId>}
     */
    static OwnerKey ownerKey(long leaderId) {
        return new OwnerKey(PLUGIN_KEY.value(), "guild-leader/" + leaderId);
    }

    /**
     * Explains why the running Core cannot carry Guilds, or returns null when it can.
     *
     * @param version Core's reported API version
     * @param platformCapabilities the capabilities Core's platform reports
     * @return the startup failure message, or null
     */
    static String validationFailure(ApiVersion version, Set<ActorCapability> platformCapabilities) {
        if (version == null || !version.supports(REQUIRED_API)) {
            return "EpicAI Guilds requires EpicAI-Core API " + requiredVersions() + "; Core reports " + version;
        }
        Set<ActorCapability> available = platformCapabilities == null ? Set.of() : platformCapabilities;
        EnumSet<ActorCapability> missing = EnumSet.copyOf(REQUIRED_CAPABILITIES);
        missing.removeAll(available);
        return missing.isEmpty() ? null : "EpicAI-Core is missing required platform capabilities: " + missing;
    }
}
