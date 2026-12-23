package ai.epic.guilds.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * What {@code config.yml} and {@code messages.yml} hold: both files parsed, with the bundled ones as
 * their defaults. The plugin keeps the pair it runs with, so that a reload can tell what it would
 * change before it changes anything.
 *
 * <p>{@link #read} refuses a file that is not valid YAML, as {@link VersionedConfigUpdater} does at
 * startup, and takes a missing one as empty. Whether the values make sense is for
 * {@link GuildConfigLoader} and {@link MessageService} to say. It reads the plugin's data folder and
 * writes nothing. Bukkit's configurations can be changed, so whoever holds a pair must not.
 *
 * @param config {@code config.yml}
 * @param messages {@code messages.yml}
 */
public record SettingsFiles(YamlConfiguration config, YamlConfiguration messages) {
    private static final String CONFIG = "config.yml";
    private static final String MESSAGES = "messages.yml";
    /** The files in the plugin's jar, by name. They never change while it runs, and parsing one takes a while. */
    private static final Map<String, YamlConfiguration> BUNDLED = new ConcurrentHashMap<>();
    /** What only a server start reads. A reload that finds these changed has nothing to do. */
    private static final Set<String> STARTUP_ONLY = Set.of("config-version", "messages-version", "ai-tools");

    /**
     * Reads both files as they are now.
     *
     * @param folder the plugin's data folder
     * @return what they hold
     * @throws ConfigLoadException naming the file that cannot be read or parsed, and why
     */
    public static SettingsFiles read(Path folder) {
        return new SettingsFiles(read(folder, CONFIG), read(folder, MESSAGES));
    }

    /**
     * What would be different with other files.
     *
     * @param next the files to compare with
     * @return every value that differs, sorted by file and path, without what only a server start reads
     */
    public List<SettingChange> changesTo(SettingsFiles next) {
        List<SettingChange> changes = new ArrayList<>(changes(CONFIG, config, next.config));
        changes.addAll(changes(MESSAGES, messages, next.messages));
        return List.copyOf(changes);
    }

    /**
     * The values that these files hold where changes were found.
     *
     * @param changes say where to look
     * @return by file and then by path; null where nothing is set here
     */
    public Map<String, Object> valuesAt(List<SettingChange> changes) {
        Map<String, Map<String, Object>> all = Map.of(CONFIG, values(config), MESSAGES, values(messages));
        Map<String, Map<String, Object>> found = new LinkedHashMap<>();
        changes.forEach(change -> found.computeIfAbsent(change.file(), ignored -> new LinkedHashMap<>())
                .put(change.path(), all.get(change.file()).get(change.path())));
        return new LinkedHashMap<>(found);
    }

    private static List<SettingChange> changes(String file, YamlConfiguration from, YamlConfiguration to) {
        Map<String, Object> old = values(from);
        Map<String, Object> next = values(to);
        Set<String> paths = new TreeSet<>(old.keySet());
        paths.addAll(next.keySet());
        return paths.stream()
                .filter(path -> !Objects.equals(old.get(path), next.get(path)))
                .map(path -> new SettingChange(file, path, old.get(path), next.get(path)))
                .toList();
    }

    /** Every value that the file itself sets, by its path. The loader takes an empty section for a missing one. */
    private static Map<String, Object> values(YamlConfiguration file) {
        Map<String, Object> values = new TreeMap<>();
        file.getValues(false).forEach((key, value) -> {
            if (!STARTUP_ONLY.contains(key)) {
                collect(key, value, values);
            }
        });
        return values;
    }

    private static void collect(String path, Object value, Map<String, Object> into) {
        if (value instanceof ConfigurationSection section) {
            section.getValues(false).forEach((key, child) -> collect(path + "." + key, child, into));
        } else {
            into.put(path, plain(value));
        }
    }

    private static Object plain(Object value) {
        return switch (value) {
            case null -> null;
            case Double number when !Double.isFinite(number) -> number.toString();
            case Number number -> number;
            case Boolean flag -> flag;
            case List<?> list -> list.stream().map(SettingsFiles::plain).toList();
            case Map<?, ?> map -> {
                Map<String, Object> plain = new LinkedHashMap<>();
                map.forEach((key, child) -> plain.put(String.valueOf(key), plain(child)));
                yield plain;
            }
            default -> value.toString();
        };
    }

    private static YamlConfiguration read(Path folder, String name) {
        YamlConfiguration read = new YamlConfiguration();
        Path file = folder.resolve(name);
        try {
            if (Files.exists(file)) {
                read.load(file.toFile());
            }
        } catch (InvalidConfigurationException ex) {
            Throwable reason = ex.getCause() == null ? ex : ex.getCause();
            throw new ConfigLoadException(name + " is not valid YAML: " + reason.getMessage(), ex);
        } catch (IOException ex) {
            throw new ConfigLoadException(name + " could not be read: " + ex.getMessage(), ex);
        }
        read.setDefaults(BUNDLED.computeIfAbsent(name, SettingsFiles::bundled));
        return read;
    }

    private static YamlConfiguration bundled(String name) {
        try (InputStream resource = Objects.requireNonNull(SettingsFiles.class.getResourceAsStream("/" + name))) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(resource, StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IllegalStateException("Could not read the bundled " + name, ex);
        }
    }
}
