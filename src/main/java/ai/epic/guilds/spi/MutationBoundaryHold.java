package ai.epic.guilds.spi;

import java.util.UUID;

/**
 * Service-provider seam at each {@link MutationBoundary}: a provider may leave one in-flight
 * mutation suspended at that durable boundary, as a server stop at that moment would.
 *
 * <p>EpicAI Guilds ships no provider and has no way to arm one, so a server without a provider
 * registered runs every mutation straight through. The one provider is the integration test
 * plugin in {@code acceptance/}, a separate jar that never ships. It registers through Bukkit's
 * {@code ServicesManager}; {@code MutationBoundaryHolds} looks it up at each boundary.
 *
 * <p>Contract: a {@code true} return abandons the flow where it stands. No callback runs, the
 * player mutation gate stays held and the receipt stays in its durable state until a restart and
 * the player's next fresh join recover it. A provider that throws is logged and treated as
 * {@code false}, so a broken provider cannot change a mutation's outcome.
 *
 * <p>Threading: called on the server thread or on the storage completion that continues a flow,
 * so an implementation must be thread-safe and must not block.
 */
public interface MutationBoundaryHold {
    /**
     * Decides whether to suspend one mutation at one boundary.
     *
     * @param boundary the boundary reached
     * @param playerUuid the mutating player
     * @param operationId the receipt's operation ID
     * @param benefitKind the {@code AtomicBenefitReceipt.Kind} name when
     *     {@link MutationBoundary#atomicBenefit()} is true, otherwise {@code null}
     * @return {@code true} to suspend the mutation here
     */
    boolean holdAt(MutationBoundary boundary, UUID playerUuid, UUID operationId, String benefitKind);
}
