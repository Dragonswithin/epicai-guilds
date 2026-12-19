package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CommittedEventLedgerTest {
    @Test
    void countsEachKindApartAndKeepsOperationIdsInOrder() {
        CommittedEventLedger ledger = new CommittedEventLedger();
        Map<String, Object> before = ledger.counts();
        UUID kit = UUID.randomUUID();
        UUID potion = UUID.randomUUID();

        ledger.recordAssignment();
        ledger.recordKit(kit);
        ledger.recordShop(potion, true);

        Map<String, Object> after = ledger.counts();
        assertThat(after).isNotEqualTo(before);
        assertThat(after).containsEntry("assignment", 1)
                .containsEntry("kit", 1)
                .containsEntry("boost", 0)
                .containsEntry("materialShop", 0)
                .containsEntry("potionShop", 1);
        assertThat((List<?>) after.get("operationIds"))
                .isEqualTo(List.of(kit.toString(), potion.toString()));
    }
}
