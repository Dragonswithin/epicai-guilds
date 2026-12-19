package ai.epic.guilds.api;

import java.util.Optional;

public record GuildApiResponse<T>(GuildApiResult result, T value) {
    public static <T> GuildApiResponse<T> ok(String code, String message, T value) {
        return new GuildApiResponse<>(GuildApiResult.ok(code, message), value);
    }

    public static <T> GuildApiResponse<T> fail(String code, String message) {
        return new GuildApiResponse<>(GuildApiResult.fail(code, message), null);
    }

    public boolean success() {
        return result.success();
    }

    public Optional<T> optionalValue() {
        return Optional.ofNullable(value);
    }
}
