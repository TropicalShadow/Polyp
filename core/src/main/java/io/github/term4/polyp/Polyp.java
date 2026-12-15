package io.github.term4.polyp;

import io.github.term4.polyp.platform.compatibility.SpectatorMode;
import io.github.term4.polyp.mechanics.attack.FakeHits;
import io.github.term4.polyp.platform.SharedTeam;
import io.github.term4.polyp.platform.compatibility.CompatAnimatium;
import io.github.term4.polyp.platform.compatibility.CompatCreativeGuard;
import io.github.term4.polyp.platform.compatibility.CompatPickBlock;
import io.github.term4.polyp.platform.compatibility.CompatSprint;
import io.github.term4.polyp.platform.compatibility.CompatMovement;
import io.github.term4.polyp.platform.compatibility.CompatOffhand;
import io.github.term4.polyp.platform.compatibility.CompatPlacement;
import io.github.term4.polyp.platform.compatibility.LegacyVelocityBridge;
import io.github.term4.polyp.platform.compatibility.via.ViaBridgeRpc;
import io.github.term4.polyp.platform.fixes.client.MetaFix;
import io.github.term4.polyp.platform.inventory.InventorySync;
import io.github.term4.polyp.platform.player.PolypPlayer;
import io.github.term4.polyp.platform.player.PlayerConfigApplier;
import io.github.term4.polyp.platform.player.TickPing;
import io.github.term4.polyp.tracking.ClientInfoTracker;
import io.github.term4.polyp.tracking.ClientProfile;
import io.github.term4.polyp.tracking.motion.MotionTracker;
import io.github.term4.polyp.tracking.SprintTracker;
import io.github.term4.polyp.tracking.Tracker;
import io.github.term4.polyp.fx.WorldSounds;
import io.github.term4.polyp.platform.player.CraftingGrid;
import io.github.term4.polyp.util.tick.TickSystem;
import io.github.term4.polyp.util.tick.TickScaler;
import io.github.term4.polyp.mechanics.attribute.catalog.EffectParticles;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * Main initialization class for the library: server-level options (trackers, metaFix), the node tree
 * ({@code polyp:root} -&gt; trackers / systems / api-events), the system registry, and scoped config profiles.
 */
public final class Polyp {

    private static final Logger LOG = LoggerFactory.getLogger(Polyp.class);
    private static final Polyp INSTANCE = new Polyp();

    /** Reads ViaVersion's connection-details plugin message ({@code vv:proxy_details}): the Via on a Velocity
     *  proxy telling the backend each player's real protocol. ViaProxy, a proxy in its own right, sends none. */
    public boolean viaConnectionDetails = true;

    public boolean installSprintTracker = true;
    /** Tracks per-entity air-time, launch state, and position-delta motion (drives knockback velocity). */
    public boolean installMotionTracker = true;
    /** Block-place + footstep sounds Minestom doesn't emit, played through the fx registry
     *  ({@code Fx.STEP}/{@code Fx.BLOCK_PLACE}); false skips the emitter entirely. */
    public boolean installWorldSounds = true;
    /** Refuse the player inventory's 2x2 grid; off for a server that crafts. */
    public boolean guardCraftingGrid = true;
    /** Removes the pose-change stutter (sneak/sprint/...) 1.9+ clients show under high ping. Requires {@link #installPlayerProvider}. */
    public boolean metaFix = true;
    /**
     * Installs {@link #playerFactory} as the player provider + scoped {@code PlayerConfig} application. To customize
     * the player class set {@link #playerFactory} instead of disabling this - the packet-level compat keys on it.
     */
    public boolean installPlayerProvider = true;
    /** Exact 1.8 knockback through the ViaBridge Velocity plugin. Opt in: a proxy without it costs one RPC timeout per player. */
    public boolean installViaBridge = false;

    /** Builds each connecting player. Swap for a {@code PolypPlayer} subclass to keep the whole
     *  {@code instanceof}-gated compat/fixes layer; read per-connect, so setting it after init works too. */
    public BiFunction<PlayerConnection, GameProfile, ? extends PolypPlayer> playerFactory = PolypPlayer::new;

    private final EventNode<@NotNull Event> root = EventNode.all("polyp:root");
    private final EventNode<@NotNull Event> apiEvents = EventNode.all("polyp:api-events");
    private EventNode<@NotNull Event> trackersNode;
    /** Child node -> the parent it was mounted under (root, or a caller-supplied node), for exact detach on uninstall. */
    private final Map<EventNode<? extends Event>, EventNode<? extends Event>> mounts = new ConcurrentHashMap<>();

    private ClientInfoTracker clientInfo; // built first in doInit, so no call site guards it
    private final MechanicsProfiles profiles = new MechanicsProfiles();

    private @Nullable SprintTracker sprintTracker;
    private @Nullable MotionTracker motionTracker;

    /** Installed systems, keyed by concrete type. */
    private final Map<Class<? extends MechanicsModule>, MechanicsModule> modules = new ConcurrentHashMap<>();

    private volatile boolean initialized = false;

    private Polyp() {}

    /** The JVM-wide library instance; the lookup for code that can't be handed {@link Services} (entity factories). */
    public static Polyp getInstance() { return INSTANCE; }

    /** Registers an installed system; later retrievable via {@link #module(Class)}. Called from each system's {@code install}. */
    public <M extends MechanicsModule> void register(M module) {
        MechanicsModule previous = modules.putIfAbsent(module.getClass(), module);
        if (previous != null) throw new IllegalStateException(
                module.getClass().getSimpleName() + " is already installed - install once, or unregister(...) first to swap configs");
    }

    /** Tears down an installed system (its node comes off the tree) so a fresh install may run. */
    public void unregister(Class<? extends MechanicsModule> type) {
        MechanicsModule previous = modules.remove(type);
        if (previous == null) return;
        previous.uninstall();
        if (previous.node() != null) uninstall(previous.node());
    }

    /** {@link #unregister} for every installed system (full teardown; the test harness resets per class). */
    public void unregisterAll() {
        for (Class<? extends MechanicsModule> type : List.copyOf(modules.keySet())) unregister(type);
    }

    public <M extends MechanicsModule> @Nullable M module(Class<M> type) {
        return type.cast(modules.get(type));
    }

    /** {@link #register} plus the node mount in one step; every system's {@code install} routes here. */
    public <M extends MechanicsModule> M installModule(M module) {
        register(module);
        if (module.node() != null) install(module.node());
        return module;
    }

    /**
     * {@link #installModule} onto a caller-supplied parent node instead of {@code polyp:root}: the caller owns
     * mounting {@code parent} (global handler, an instance node, a player node...), so the system fires only
     * where that tree reaches. {@code parent} must accept the system's events (an {@code EventNode.all(...)} node
     * or the global handler are the safe shapes). {@link #unregister} detaches the system node from {@code parent}.
     */
    public <M extends MechanicsModule> M installModule(M module, @NotNull EventNode<? extends Event> parent) {
        register(module);
        if (module.node() != null) install(module.node(), parent);
        return module;
    }

    public @Nullable SprintTracker sprintTracker() { return sprintTracker; }
    public @Nullable MotionTracker motionTracker() { return motionTracker; }

    /** Installs with the current options; a failed init resets the flag instead of latching a partial installation. */
    public synchronized void init() {
        if (initialized) return;
        initialized = true; // inside the lock; the internal mounts assert it
        try {
            doInit();
        } catch (RuntimeException | Error e) {
            // the mounts already made would otherwise double on the retry this flag invites
            for (Map.Entry<EventNode<? extends Event>, EventNode<? extends Event>> mount
                    : List.copyOf(mounts.entrySet())) {
                ((EventNode) mount.getValue()).removeChild(mount.getKey());
            }
            mounts.clear();
            for (EventNode<? extends Event> child : List.copyOf(root.getChildren())) root.removeChild(child);
            initialized = false;
            throw e;
        }
    }

    private void doInit() {
        // first: every install below may read it, and a null window nobody can reach is still a guard in six places
        clientInfo = new ClientInfoTracker(viaConnectionDetails);
        TickSystem.start();

        if (metaFix && !installPlayerProvider) {
            LOG.warn("metaFix is enabled but installPlayerProvider is not - the meta fix needs the PolypPlayer"
                    + " provider and will be inert (keep the provider on and set playerFactory instead).");
        }
        if (metaFix) MetaFix.installListeners();
        CompatMovement.install(this); // plain server API: covers foreign-provider players, so not provider-gated
        if (installPlayerProvider) {
            // reads the field per-connect, not bound at init: a factory set late still takes effect
            MinecraftServer.getConnectionManager().setPlayerProvider((conn, profile) -> playerFactory.apply(conn, profile));
            PlayerConfigApplier.install(this);
            InventorySync.install(this);
            TickPing.install(this); // inert unless PlayerConfig.tickPing
            // inert unless CompatConfig.disableOffhand
            CompatOffhand.install(this);
            // inert unless CompatConfig.blockPlaceReach
            CompatPlacement.install(this);
            // strips attack_range off creative-echoed items, so the client-view stamp never becomes server state
            CompatCreativeGuard.install(this);
            // 1.8 middle-click: a block already in the hotbar switches to it instead of overwriting the held slot
            CompatPickBlock.install(this);
            // inert unless CompatConfig.suppressSwim / suppressSprint
            CompatSprint.install(this);
        }
        // the one lib scoreboard team; features enroll, this cleans up on disconnect
        SharedTeam.install(this);
        SpectatorMode.install(this);
        EffectParticles.install(this); // the swirl other players see: vanilla mirrors effects into the metadata
        // inert unless AttackConfig.fakeHits or CompatConfig.fistRayHits
        FakeHits.install(this);
        if (installWorldSounds) WorldSounds.install(this);
        if (guardCraftingGrid) CraftingGrid.install(this);
        profiles.onChange(changed -> {
            if (changed != null) {
                if (installPlayerProvider) PlayerConfigApplier.apply(this, changed);
                return;
            }
            refreshGlobalScaling();
            if (installPlayerProvider) PlayerConfigApplier.applyAll(this);
        });
        refreshGlobalScaling();
        // per-subject scope: one world can run dilated (simulated TPS) while the rest doesn't
        TickScaler.resolver(subject -> profiles.resolve(subject, MechanicsKeys.TICK_SCALING));

        MinecraftServer.getGlobalEventHandler().addChild(root);
        root.addChild(apiEvents);

        trackersNode = EventNode.all("polyp:trackers");
        root.addChild(trackersNode);

        if (installSprintTracker) mountTracker(sprintTracker = new SprintTracker());
        if (installMotionTracker) mountTracker(motionTracker = new MotionTracker(profiles));
        // the client-info hub also routes Animatium handshakes
        if (viaConnectionDetails || installPlayerProvider) mountTracker(clientInfo);
        if (installPlayerProvider) {
            CompatAnimatium.install(this);
            if (installViaBridge) ViaBridgeRpc.install(this);
            LegacyVelocityBridge.install(this); // Animatium shorts need no proxy; the 1.8 route checks the bridge
        }
    }

    /** Starts a tracker and mounts it under {@code polyp:trackers}. */
    public void mountTracker(Tracker tracker) {
        ensureInitialized();
        mountTracker(tracker, trackersNode);
    }

    /** Starts a tracker and mounts it under a caller-supplied parent instead of {@code polyp:trackers}. */
    public void mountTracker(Tracker tracker, @NotNull EventNode<? extends Event> parent) {
        ensureInitialized();
        tracker.start();
        install(tracker.node(), parent);
    }

    public Services services() {
        ensureInitialized();
        return new Services(this);
    }

    /** Never null once {@link #init} has run - it is the first thing built. */
    public @NotNull ClientInfoTracker clientInfo() {
        ensureInitialized();
        return clientInfo;
    }

    /**
     * A per-player view of client-side info: protocol version, Animatium status, and a typed store keyed by
     * {@code ClientKey} for custom data. A fresh lightweight view each call.
     */
    public ClientProfile client(@NotNull Player player) {
        ensureInitialized();
        return clientInfo.of(player);
    }

    /** Scoped config profiles; assignable before {@link #init()} and swappable at runtime. */
    public MechanicsProfiles profiles() { return profiles; }

    private void refreshGlobalScaling() {
        TickScaler.setGlobal(profiles.resolve(null, MechanicsKeys.TICK_SCALING));
    }

    /**
     * Convenience node for Polyp API event listeners. API events dispatch through the global handler, so
     * listening here or on {@code MinecraftServer.getGlobalEventHandler()} both work.
     */
    public EventNode<@NotNull Event> events() {
        ensureInitialized();
        return apiEvents;
    }

    /** The root Polyp node: the default mount parent for every {@code install(Polyp...)} path. */
    public EventNode<@NotNull Event> root() {
        return root;
    }

    /** Installs a node under the root Polyp node. */
    public void install(EventNode<? extends @NotNull Event> node) {
        ensureInitialized();
        mount(node, root);
    }

    /**
     * Installs a node under a caller-supplied parent instead of the root: the caller owns {@code parent}'s own
     * mounting (global handler, instance node, player node...). {@link #uninstall} detaches from that parent.
     */
    public void install(EventNode<? extends @NotNull Event> node, @NotNull EventNode<? extends Event> parent) {
        ensureInitialized();
        mount(node, parent);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void mount(EventNode<? extends Event> node, EventNode<? extends Event> parent) {
        mounts.put(node, parent);
        ((EventNode) parent).addChild(node);
    }

    /** Removes {@code node} from whichever parent it was installed under (root or a caller-supplied node). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void uninstall(EventNode<? extends @NotNull Event> node) {
        EventNode<? extends Event> parent = mounts.remove(node);
        if (parent != null) ((EventNode) parent).removeChild(node);
        else root.removeChild(node);
    }

    private void ensureInitialized() {
        if (!initialized) throw new IllegalStateException("Polyp has not been initialized");
    }

    public boolean isInitialized() {
        return initialized;
    }
}
