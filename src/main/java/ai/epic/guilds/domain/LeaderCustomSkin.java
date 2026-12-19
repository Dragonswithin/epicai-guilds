package ai.epic.guilds.domain;

public record LeaderCustomSkin(
        String textureValue,
        String textureSignature
) {
    public LeaderCustomSkin {
        if (textureValue == null || textureValue.isBlank()) {
            throw new IllegalArgumentException("leader custom skin texture value cannot be blank");
        }
        if (textureSignature == null) {
            textureSignature = "";
        }
    }

    public boolean signed() {
        return !textureSignature.isBlank();
    }
}
