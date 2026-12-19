package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AcceptanceJsonTest {
    @Test
    void replyIsOnePrefixedAsciiLineThatKeepsNulls() {
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("ok", true);
        reply.put("name", "§aSchöne<tag>");
        reply.put("error", null);

        String line = AcceptanceJson.line(reply);

        assertThat(line).startsWith(AcceptanceJson.PREFIX);
        assertThat(line).doesNotContain("\n");
        assertThat(line.chars().allMatch(character -> character < 0x80)).isTrue();
        assertThat(line).contains("\"error\":null");
        assertThat(line).contains("\\u00a7aSch\\u00f6ne<tag>");
    }
}
