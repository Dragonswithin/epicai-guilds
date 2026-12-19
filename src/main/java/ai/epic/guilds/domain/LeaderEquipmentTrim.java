package ai.epic.guilds.domain;

public record LeaderEquipmentTrim(
        String materialKey,
        String patternKey
) {
    public LeaderEquipmentTrim {
        if (materialKey == null || materialKey.isBlank()) {
            throw new IllegalArgumentException("leader equipment trim material key cannot be blank");
        }
        if (patternKey == null || patternKey.isBlank()) {
            throw new IllegalArgumentException("leader equipment trim pattern key cannot be blank");
        }
    }
}
