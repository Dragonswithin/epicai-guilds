package ai.epic.guilds.config;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.format.DateTimeFormatter;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public final class VersionedConfigUpdater {
    private static final DateTimeFormatter BACKUP_TIMESTAMP = DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss")
            .withZone(java.time.ZoneOffset.UTC);

    private final Clock clock;

    public VersionedConfigUpdater(Clock clock) {
        this.clock = clock;
    }

    public UpdateResult update(File targetFile, String resourcePath, InputStream defaultResource, String versionKey) {
        if (defaultResource == null) {
            throw new ConfigLoadException("Missing bundled resource: " + resourcePath);
        }
        try {
            byte[] defaultBytes = defaultResource.readAllBytes();
            int bundledVersion = version(defaultBytes, resourcePath, versionKey);
            Path target = targetFile.toPath();
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            if (!Files.exists(target)) {
                Files.write(target, defaultBytes);
                return new UpdateResult(true, true, 0, bundledVersion, null);
            }

            int installedVersion = version(Files.readAllBytes(target), targetFile.getName(), versionKey, 0);
            if (installedVersion >= bundledVersion) {
                return new UpdateResult(false, false, installedVersion, bundledVersion, null);
            }

            Path backup = backupPath(target, installedVersion);
            Files.copy(target, backup, StandardCopyOption.COPY_ATTRIBUTES);
            Files.write(target, defaultBytes);
            return new UpdateResult(true, false, installedVersion, bundledVersion, backup.toFile());
        } catch (IOException ex) {
            throw new ConfigLoadException("Could not update " + resourcePath + ": " + ex.getMessage(), ex);
        }
    }

    private Path backupPath(Path target, int installedVersion) throws IOException {
        String timestamp = BACKUP_TIMESTAMP.format(clock.instant());
        String baseName = target.getFileName() + ".v" + installedVersion + "." + timestamp + ".bak";
        Path backup = target.resolveSibling(baseName);
        int counter = 1;
        while (Files.exists(backup)) {
            backup = target.resolveSibling(baseName + "." + counter);
            counter++;
        }
        return backup;
    }

    private int version(byte[] bytes, String source, String versionKey) {
        int version = version(bytes, source, versionKey, -1);
        if (version <= 0) {
            throw new ConfigLoadException(source + " must define positive " + versionKey);
        }
        return version;
    }

    private int version(byte[] bytes, String source, String versionKey, int missingValue) {
        YamlConfiguration config = new YamlConfiguration();
        try {
            config.loadFromString(new String(bytes, StandardCharsets.UTF_8));
        } catch (InvalidConfigurationException ex) {
            throw new ConfigLoadException("Could not parse " + source + ": " + ex.getMessage(), ex);
        }
        return config.contains(versionKey) ? config.getInt(versionKey, missingValue) : missingValue;
    }

    public record UpdateResult(
            boolean changed,
            boolean created,
            int previousVersion,
            int bundledVersion,
            File backupFile
    ) {
    }
}
