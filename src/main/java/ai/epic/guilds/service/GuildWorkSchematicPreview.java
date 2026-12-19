package ai.epic.guilds.service;

import java.util.List;

public record GuildWorkSchematicPreview(List<GuildWorkBlockOffset> blocks, int blockCount) {
    public GuildWorkSchematicPreview {
        blocks = List.copyOf(blocks);
        if (blockCount < 0) {
            throw new IllegalArgumentException("block count cannot be negative");
        }
    }
}
