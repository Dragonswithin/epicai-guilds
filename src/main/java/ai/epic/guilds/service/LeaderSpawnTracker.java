package ai.epic.guilds.service;

import java.util.HashSet;
import java.util.Set;

final class LeaderSpawnTracker {
    private final Set<String> inProgress = new HashSet<>();

    boolean begin(String guildId) {
        synchronized (inProgress) {
            return inProgress.add(guildId);
        }
    }

    void end(String guildId) {
        synchronized (inProgress) {
            inProgress.remove(guildId);
        }
    }

    void clear() {
        synchronized (inProgress) {
            inProgress.clear();
        }
    }
}
