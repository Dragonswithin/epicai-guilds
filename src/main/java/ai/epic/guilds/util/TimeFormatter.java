package ai.epic.guilds.util;

import java.time.Duration;

public final class TimeFormatter {
    private TimeFormatter() {
    }

    public static String concise(Duration duration) {
        if (duration.isZero() || duration.isNegative()) {
            return "now";
        }
        long seconds = duration.toSeconds();
        long days = seconds / 86_400;
        long hours = (seconds % 86_400) / 3_600;
        long minutes = (seconds % 3_600) / 60;

        if (days > 0) {
            return days + "d " + hours + "h";
        }
        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }
        if (minutes > 0) {
            return minutes + "m";
        }
        return seconds + "s";
    }
}
