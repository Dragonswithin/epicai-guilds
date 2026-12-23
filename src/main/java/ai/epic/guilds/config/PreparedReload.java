package ai.epic.guilds.config;

import java.util.List;

/**
 * A reload of both settings files that has been read and checked and not made yet.
 * {@code /epicaiguilds reload} makes it at once, and the AI tools first say what it changes.
 * Server thread only.
 *
 * @param changes every value that it changes, see {@link SettingsFiles#changesTo}
 * @param make makes it
 */
public record PreparedReload(List<SettingChange> changes, Runnable make) {
}
