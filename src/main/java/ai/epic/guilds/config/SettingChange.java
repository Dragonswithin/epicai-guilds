package ai.epic.guilds.config;

/**
 * One value that two {@link SettingsFiles} hold differently. Values are texts, numbers, booleans,
 * lists and maps with text keys.
 *
 * @param file {@code config.yml} or {@code messages.yml}
 * @param path where in the file, as in {@code settings.assignment-count}
 * @param from the value of the first, or null when it is not set there
 * @param to the value of the second, or null when it is not set there
 */
public record SettingChange(String file, String path, Object from, Object to) {
}
