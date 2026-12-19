package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.api.GuildAssignmentSnapshot;
import ai.epic.guilds.api.GuildMemberSnapshot;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The public-API half of a snapshot: one member read then one Assignment read through
 * {@link EpicAiGuildsApi}, finishing on the server thread. Reads over the storage thread span
 * ticks, which is why {@link SnapshotCollector} brackets them with its stability checks.
 */
interface MemberReads {
    /**
     * The outcome of one read pair.
     *
     * @param ok whether both reads succeeded
     * @param code the failing result code, or {@code ok}
     * @param member the member, or null on failure
     * @param assignments the Assignments, or an empty list on failure
     */
    record Read(boolean ok, String code, GuildMemberSnapshot member, List<GuildAssignmentSnapshot> assignments) {
        Map<String, Object> memberJson() {
            if (member == null) {
                return null;
            }
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("playerUuid", member.playerUuid().toString());
            json.put("playerName", member.playerName());
            json.put("guildId", member.guildId());
            json.put("guildXp", member.guildXp());
            json.put("guildLevel", member.guildLevel());
            return json;
        }

        List<Map<String, Object>> assignmentsJson() {
            List<GuildAssignmentSnapshot> rows = new ArrayList<>(assignments);
            rows.sort(Comparator.comparingLong(GuildAssignmentSnapshot::id));
            return rows.stream().map(Read::assignmentJson).toList();
        }

        private static Map<String, Object> assignmentJson(GuildAssignmentSnapshot assignment) {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("id", assignment.id());
            json.put("taskId", assignment.taskId());
            json.put("type", String.valueOf(assignment.type()));
            json.put("goal", assignment.goal());
            json.put("progress", assignment.progress());
            json.put("guildXp", assignment.guildXp());
            json.put("complete", assignment.complete());
            json.put("turnedIn", assignment.turnedIn());
            return json;
        }
    }

    void read(UUID playerUuid, Consumer<Read> done);

    /** The live implementation; {@code onMain} returns a completion to the server thread. */
    static MemberReads of(EpicAiGuildsApi api, Consumer<Runnable> onMain) {
        return (playerUuid, done) -> api.member(playerUuid, member -> onMain.accept(() -> {
            if (!member.success() || member.value() == null) {
                done.accept(new Read(false, member.result().code(), null, List.of()));
                return;
            }
            api.assignments(playerUuid, assignments -> onMain.accept(() -> {
                Collection<GuildAssignmentSnapshot> rows = assignments.value();
                if (!assignments.success() || rows == null) {
                    done.accept(new Read(false, assignments.result().code(), member.value(), List.of()));
                    return;
                }
                done.accept(new Read(true, "ok", member.value(), List.copyOf(rows)));
            }));
        }));
    }
}
