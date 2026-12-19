package ai.epic.guilds.domain;

import java.util.List;

public record LeaderReplacement(List<LeaderRecord> previousLeaders, LeaderRecord leader) {
    public LeaderReplacement {
        previousLeaders = List.copyOf(previousLeaders);
    }
}
