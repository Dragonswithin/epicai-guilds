package ai.epic.guilds.api;

/**
 * Generic result for public EpicAI Guilds API operations.
 *
 * @param success whether the operation succeeded
 * @param code stable machine-readable result code
 * @param message human-readable diagnostic message
 */
public record GuildApiResult(boolean success, String code, String message) {
    public static GuildApiResult ok(String code, String message) {
        return new GuildApiResult(true, code, message);
    }

    public static GuildApiResult fail(String code, String message) {
        return new GuildApiResult(false, code, message);
    }
}
