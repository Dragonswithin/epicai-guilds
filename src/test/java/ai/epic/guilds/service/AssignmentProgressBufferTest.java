package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.TaskType;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class AssignmentProgressBufferTest {
    @Test
    void preservesProgressInOrderUntilAuthoritativeStateIsReady() {
        AssignmentProgressBuffer buffer = new AssignmentProgressBuffer();
        UUID playerUuid = UUID.randomUUID();
        Set<String> enchantments = new HashSet<>(Set.of("fortune"));
        AssignmentProgressBuffer.Progress first = new AssignmentProgressBuffer.Progress(
                TaskType.BREAK_BLOCK, Material.STONE, null, null, enchantments, null, 1);
        AssignmentProgressBuffer.Progress second = new AssignmentProgressBuffer.Progress(
                TaskType.CRAFT_ITEM, Material.CHEST, null, null, Set.of(), null, 2);

        buffer.begin(playerUuid);
        assertThat(buffer.bufferIfActive(playerUuid, first)).isTrue();
        assertThat(buffer.bufferIfActive(playerUuid, second)).isTrue();
        enchantments.add("silk_touch");
        buffer.end(playerUuid);

        assertThat(buffer.hasPending(playerUuid)).isTrue();
        assertThat(buffer.drain(playerUuid)).containsExactly(first, second);
        assertThat(first.enchantments()).containsExactly("fortune");
        assertThat(buffer.hasPending(playerUuid)).isFalse();
        assertThat(buffer.drain(playerUuid)).isEmpty();
    }

    @Test
    void buffersOnlyDuringAnAssignmentTurnIn() {
        AssignmentProgressBuffer buffer = new AssignmentProgressBuffer();
        UUID playerUuid = UUID.randomUUID();
        AssignmentProgressBuffer.Progress progress = new AssignmentProgressBuffer.Progress(
                TaskType.BREAK_BLOCK, Material.STONE, null, null, Set.of(), null, 1);

        assertThat(buffer.bufferIfActive(playerUuid, progress)).isFalse();
        buffer.begin(playerUuid);
        assertThatThrownBy(() -> buffer.begin(playerUuid))
                .isInstanceOf(IllegalStateException.class);
        buffer.end(playerUuid);
        assertThat(buffer.bufferIfActive(playerUuid, progress)).isFalse();
    }

    @Test
    void explicitlyBuffersProgressForAnOlderSharedGateOwner() {
        AssignmentProgressBuffer buffer = new AssignmentProgressBuffer();
        UUID playerUuid = UUID.randomUUID();
        AssignmentProgressBuffer.Progress progress = new AssignmentProgressBuffer.Progress(
                TaskType.BREAK_BLOCK, Material.STONE, null, null, Set.of(), null, 1);

        assertThat(buffer.bufferIfActive(playerUuid, progress)).isFalse();
        buffer.buffer(playerUuid, progress);

        assertThat(buffer.hasPending(playerUuid)).isTrue();
        assertThat(buffer.drain(playerUuid)).containsExactly(progress);
    }
}
