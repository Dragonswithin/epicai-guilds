package ai.epic.guilds.tools;

import java.util.List;
import java.util.Map;

/** Reads the answers of AI tools in tests as a caller gets them: written by {@link ToolJson} and read back. */
final class ToolAnswers {
    private ToolAnswers() {
    }

    /** The answer after its way through the socket, where every whole number is a {@code Long}. */
    static Map<String, Object> through(Map<String, Object> answer) {
        return inner(ToolJson.object("answer", ToolJson.read(ToolJson.write(answer))), "answer");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> inner(Map<String, Object> answer, String name) {
        return (Map<String, Object>) answer.get(name);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> rows(Map<String, Object> answer, String name) {
        return (List<Map<String, Object>>) answer.get(name);
    }
}
