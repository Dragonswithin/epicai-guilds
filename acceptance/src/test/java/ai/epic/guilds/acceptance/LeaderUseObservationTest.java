package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.inventory.EquipmentSlot;
import org.junit.jupiter.api.Test;

/** Checks that native cancellation and menu counts stay separate and refer to the selected player and body. */
class LeaderUseObservationTest {
    @Test
    void countsExactHandsCancellationAndDeliveredMenusAndResetsForEachVisit() {
        var probe = new LeaderUseObservation();
        UUID player = UUID.randomUUID(), body = UUID.randomUUID(), other = UUID.randomUUID();
        probe.command(List.of(player.toString(), body.toString()));
        probe.recordUse(player, body, EquipmentSlot.HAND, "interact", true);
        probe.recordUse(player, body, EquipmentSlot.OFF_HAND, "interactAt", true);
        probe.recordUse(player, other, EquipmentSlot.HAND, "interact", false);
        probe.recordUse(other, body, EquipmentSlot.HAND, "interact", false);
        probe.recordMenu(other, "ai.epic.guilds.service.GuildMenuHolder");
        probe.recordMenu(player, "UnrelatedMenu");
        probe.recordMenu(player, "ai.epic.guilds.service.GuildMenuHolder");
        var result = probe.command(List.of("result"));
        assertThat(result.get("menus")).isEqualTo(1);
        assertThat(result.get("uses")).isEqualTo(Map.of("interact.HAND.cancelled", 1, "interactAt.OFF_HAND.cancelled", 1));
        assertThat(probe.command(List.of(player.toString(), other.toString())).get("menus")).isEqualTo(0);
    }
}
