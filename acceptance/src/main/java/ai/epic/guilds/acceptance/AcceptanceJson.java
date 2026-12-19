package ai.epic.guilds.acceptance;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/**
 * Writes a harness reply as the single console line {@code the external test driver} parses.
 *
 * <p>The line is pure ASCII because RCON splits a long reply into packets of 4096 bytes and the
 * reader decodes each packet alone, so a multi-byte character across that boundary would be lost.
 * Non-ASCII characters become JSON's six-character unicode escapes, which also keeps out
 * Minecraft's section-sign formatting codes.
 */
final class AcceptanceJson {
    static final String PREFIX = "GUILDS_ACCEPT ";
    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    private AcceptanceJson() {
    }

    static String line(Object value) {
        return PREFIX + ascii(GSON.toJson(value));
    }

    static String ascii(String json) {
        StringBuilder escaped = new StringBuilder(json.length());
        for (int index = 0; index < json.length(); index++) {
            char character = json.charAt(index);
            if (character < 0x80) {
                escaped.append(character);
            } else {
                escaped.append(String.format("\\u%04x", (int) character));
            }
        }
        return escaped.toString();
    }
}
