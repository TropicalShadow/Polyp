package io.github.term4.polyp.platform.compatibility;

import io.github.term4.polyp.Polyp;
import io.github.term4.polyp.platform.player.PolypPlayer;
import net.minestom.server.event.EventFilter;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.inventory.CreativeInventoryActionEvent;
import net.minestom.server.event.trait.PlayerEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Seals the client-view item rewrites ({@link CompatState#rewriteItems}) against the one path that leaks them into
 * server state: creative slots are client-authoritative, so an affected client echoes the rewritten item back
 * ({@link CreativeInventoryActionEvent}) and the server would store the phantom, from where it spreads to drops and
 * other viewers. Inert for unaffected clients; needs the {@link PolypPlayer} provider.
 */
public final class CompatCreativeGuard {

    private CompatCreativeGuard() {}

    public static void install(Polyp polyp) {
        install(polyp, null);
    }

    /** Installs onto a caller-supplied parent node instead of {@code polyp:root}; {@code parent} must accept this system's events. */
    public static void install(EventNode<? extends Event> parent) {
        install(Polyp.getInstance(), parent);
    }

    private static void install(Polyp polyp, @Nullable EventNode<? extends Event> parent) {
        EventNode<@NotNull PlayerEvent> node = EventNode.type("polyp:compat-creative-guard", EventFilter.PLAYER);
        node.addListener(CreativeInventoryActionEvent.class, e -> {
            if (e.getPlayer() instanceof PolypPlayer op) e.setClickedItem(op.compat().sanitizeInboundItem(e.getClickedItem()));
        });
        if (parent == null) polyp.install(node);
        else polyp.install(node, parent);
    }
}
