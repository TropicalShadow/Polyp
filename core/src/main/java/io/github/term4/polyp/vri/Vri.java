package io.github.term4.polyp.vri;

import io.github.term4.polyp.api.event.item.ItemSpawnEvent;
import io.github.term4.polyp.MechanicsKeys;
import io.github.term4.polyp.ScopedSystem;
import io.github.term4.polyp.Polyp;
import io.github.term4.polyp.world.WorldPolicy;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.entity.EntityItemMergeEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * VRI (Vanilla Re-Implemented): world behaviors Minestom omits - crack overlay, block drops, item pickup/drop,
 * fire-break parity (chests, deaths later). Each behavior reads {@link #configFor} per event: the subject's profile
 * chain decides, and the install config only answers where no scope sets the member. The shipped presets carry
 * {@link VriConfig#all()}, so {@link #install(Polyp)} is the usual form. Drop spawns fire {@link ItemSpawnEvent}.
 * Break FX (world event 2001) is native in {@code breakBlock} - don't re-add it.
 */
public final class Vri extends ScopedSystem<VriConfig> {

    private final EventNode<@NotNull Event> node;

    private Vri(Polyp polyp, VriConfig config) {
        super(polyp, MechanicsKeys.VRI, config);
        this.node = EventNode.all("polyp:vri");
    }

    @Override public EventNode<@NotNull Event> node() { return node; }

    private final java.util.List<Runnable> teardown = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** A feature's release for whatever it armed outside the node (a JVM-once tick hook's live reference). */
    void onUninstall(@NotNull Runnable release) { teardown.add(release); }

    @Override public void uninstall() {
        teardown.forEach(Runnable::run);
        teardown.clear();
    }

    /** Every knob from the profile chain, unset = off; the presets' {@link VriConfig#all()} is where it usually comes from. */
    public static Vri install(@NotNull Polyp polyp) {
        return install(polyp, VriConfig.builder().build());
    }

    /** Installs onto a caller-supplied parent node instead of {@code polyp:root}; {@code parent} must accept this system's events. */
    public static Vri install(EventNode<? extends Event> parent) {
        return install(parent, VriConfig.builder().build());
    }

    /** {@link #install(Polyp)} with {@code config} answering where no scope sets the member. */
    public static Vri install(@NotNull Polyp polyp, @NotNull VriConfig config) {
        return install(polyp, config, null);
    }

    /** Installs onto a caller-supplied parent node instead of {@code polyp:root}; {@code parent} must accept this system's events. */
    public static Vri install(EventNode<? extends Event> parent, @NotNull VriConfig config) {
        return install(Polyp.getInstance(), config, parent);
    }

    private static Vri install(@NotNull Polyp polyp, @NotNull VriConfig config,
                               @Nullable EventNode<? extends Event> parent) {
        Vri system = new Vri(polyp, config);
        // not a toggle: Minestom's item-merge scan is instance-wide (like the pickup scan ItemPickup gates) -
        // co-located items from different worlds would absorb each other
        system.node.addListener(EntityItemMergeEvent.class, e -> {
            if (!WorldPolicy.canAffect(e.getEntity(), e.getMerged())) e.setCancelled(true);
        });
        BlockBreakProgress.install(system.node, system);
        BlockDrops.install(system.node, system);
        ItemPickup.install(system.node, system);
        ItemDrop.install(system.node, system);
        FireBreaks.install(system.node, system);
        TntIgnite.install(system.node, system);
        if (parent == null) polyp.installModule(system);
        else polyp.installModule(system, parent);
        return system;
    }
}
