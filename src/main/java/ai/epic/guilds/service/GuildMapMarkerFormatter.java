package ai.epic.guilds.service;

import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import java.util.Locale;

final class GuildMapMarkerFormatter {
    private GuildMapMarkerFormatter() {
    }

    static String markerId(String guildId) {
        String normalized = guildId == null ? "" : guildId.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
        return "guildmaster-" + normalized;
    }

    static String markerLabel(GuildDefinition guild) {
        return guild.name();
    }

    static String markerDetail(GuildDefinition guild, LeaderRecord leader) {
        return "<strong>" + escapeHtml(guild.name()) + "</strong><br/>"
                + "Guildmaster<br/>"
                + "X: " + blockCoordinate(leader.x()) + " "
                + "Y: " + blockCoordinate(leader.y()) + " "
                + "Z: " + blockCoordinate(leader.z());
    }

    private static long blockCoordinate(double value) {
        return Math.round(Math.floor(value));
    }

    private static String escapeHtml(String text) {
        return text
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
