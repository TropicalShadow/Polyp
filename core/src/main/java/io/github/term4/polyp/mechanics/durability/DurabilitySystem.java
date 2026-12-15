package io.github.term4.polyp.mechanics.durability;

import io.github.term4.polyp.MechanicsKeys;
import io.github.term4.polyp.config.FieldValue;
import io.github.term4.polyp.ScopedSystem;
import io.github.term4.polyp.Polyp;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.LivingEntity;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Item durability (damage-on-use). Per-scope config via {@code DURABILITY}.
 *
 * <p><b>Stub:</b> the API surface is in place, but no durability is consumed yet (TODO).
 */
public final class DurabilitySystem extends ScopedSystem<DurabilityConfig> {

    private final EventNode<@NotNull Event> node;

    public DurabilitySystem(Polyp polyp, DurabilityConfig config) {
        super(polyp, MechanicsKeys.DURABILITY, config);
        this.node = EventNode.all("polyp:durability");
    }

    public EventNode<@NotNull Event> node() { return node; }

    /** Active by default; only an explicit {@code enabled(false)} disables. */
    public boolean enabled(@Nullable Entity subject) {
        return !Boolean.FALSE.equals(FieldValue.resolve(configFor(subject).enabled, new DurabilityConfig.DurabilityContext(subject)));
    }

    /** Whether {@link #damage} does anything at all. False for now: callers that price a charge can say so. */
    public boolean consumes() {
        return false;
    }

    /**
     * The combat/mining/Thorns entry point. <b>Stub:</b> a no-op until the durability logic lands, so every
     * charge billed through it is silently free - {@link #consumes} is how a caller finds that out.
     */
    public void damage(LivingEntity holder, EquipmentSlot slot, int amount) {
        if (!enabled(holder)) return;
        if (STUB_WARNED.compareAndSet(false, true)) {
            LOGGER.warn("durability is a stub: the {} charge on {} and every later one are free", amount, slot);
        }
        // TODO(durability): consume Unbreaking, decrement the stack's damage component, break + emit the item on overflow.
    }

    private static final java.util.concurrent.atomic.AtomicBoolean STUB_WARNED = new java.util.concurrent.atomic.AtomicBoolean();
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(DurabilitySystem.class);

    /** Installs the system active (a per-scope {@code MechanicsProfile.durability} config can disable it). */
    public static DurabilitySystem install(Polyp polyp) {
        return install(polyp, DurabilityConfig.builder().build());
    }

    /** Installs onto a caller-supplied parent node instead of {@code polyp:root}; {@code parent} must accept this system's events. */
    public static DurabilitySystem install(EventNode<? extends Event> parent) {
        return install(parent, DurabilityConfig.builder().build());
    }

    public static DurabilitySystem install(Polyp polyp, DurabilityConfig cfg) {
        return install(polyp, cfg, null);
    }

    /** Installs onto a caller-supplied parent node instead of {@code polyp:root}; {@code parent} must accept this system's events. */
    public static DurabilitySystem install(EventNode<? extends Event> parent, DurabilityConfig cfg) {
        return install(Polyp.getInstance(), cfg, parent);
    }

    private static DurabilitySystem install(Polyp polyp, DurabilityConfig cfg,
                                            @Nullable EventNode<? extends Event> parent) {
        DurabilitySystem system = new DurabilitySystem(polyp, cfg);
        if (parent == null) polyp.installModule(system);
        else polyp.installModule(system, parent);
        return system;
    }
}
