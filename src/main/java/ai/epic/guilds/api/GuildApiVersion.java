package ai.epic.guilds.api;

/**
 * Public EpicAI Guilds API version. Breaking changes increment major; compatible additions increment minor.
 */
public record GuildApiVersion(int major, int minor) {
    @Override
    public String toString() {
        return major + "." + minor;
    }
}
