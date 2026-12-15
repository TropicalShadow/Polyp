package io.github.term4.polyp;

import io.github.term4.polyp.mechanics.attack.AttackSystem;
import io.github.term4.polyp.mechanics.attribute.AttributeSystem;
import io.github.term4.polyp.mechanics.blocking.BlockingSystem;
import io.github.term4.polyp.mechanics.consumable.ConsumableSystem;
import io.github.term4.polyp.mechanics.damage.DamageSystem;
import io.github.term4.polyp.mechanics.durability.DurabilitySystem;
import io.github.term4.polyp.mechanics.explosion.ExplosionSystem;
import io.github.term4.polyp.mechanics.hunger.HungerSystem;
import io.github.term4.polyp.mechanics.knockback.KnockbackSystem;
import io.github.term4.polyp.mechanics.projectile.ProjectileSystem;
import io.github.term4.polyp.presets.vanilla18.Attributes;
import io.github.term4.polyp.presets.vanilla18.Damage;
import io.github.term4.polyp.presets.vanilla18.Knockback;
import io.github.term4.polyp.platform.fixes.FixToggleConfig;
import io.github.term4.polyp.platform.fixes.FixesConfig;
import io.github.term4.polyp.platform.fixes.FixesSystem;
import io.github.term4.polyp.platform.fixes.client.LegacyInventorySlotFix;
import io.github.term4.polyp.platform.fixes.client.EquipmentSlotsFix;
import io.github.term4.polyp.testsupport.HeadlessServerTest;
import io.github.term4.polyp.mechanics.attack.AttackConfig;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.LivingEntity;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Install is once-only: a duplicate throws instead of stacking listeners; unregister allows an explicit swap. */
class ModuleReinstallTest extends HeadlessServerTest {

    private record Case(String name, Class<? extends MechanicsModule> type, Supplier<MechanicsModule> install) {}

    @Test
    void duplicateInstallThrowsAndUnregisterAllowsAFreshOne() {
        List<Case> cases = List.of(
                new Case("damage", DamageSystem.class, () -> DamageSystem.install(polyp, Damage.config())),
                new Case("knockback", KnockbackSystem.class, () -> KnockbackSystem.install(polyp, Knockback.melee())),
                new Case("attributes", AttributeSystem.class, () -> AttributeSystem.install(polyp, Attributes.config())),
                new Case("attack", AttackSystem.class, () -> AttackSystem.install(polyp)),
                new Case("hunger", HungerSystem.class, () -> HungerSystem.install(polyp)),
                new Case("consumable", ConsumableSystem.class, () -> ConsumableSystem.install(polyp)),
                new Case("blocking", BlockingSystem.class, () -> BlockingSystem.install(polyp)),
                new Case("projectile", ProjectileSystem.class, () -> ProjectileSystem.install(polyp)),
                new Case("explosion", ExplosionSystem.class, () -> ExplosionSystem.install(polyp)),
                new Case("durability", DurabilitySystem.class, () -> DurabilitySystem.install(polyp)),
                new Case("fixes", FixesSystem.class, () -> FixesSystem.install(polyp)));
        for (Case c : cases) {
            polyp.unregister(c.type()); // the harness pre-installs damage/knockback/attributes
            MechanicsModule first = c.install().get();
            assertNotNull(first.node().getParent(), c.name() + ": install attaches the node");
            assertThrows(IllegalStateException.class, () -> c.install().get(), c.name() + ": duplicate install throws");
            assertSame(first, polyp.module(c.type()), c.name() + ": the registry keeps the live install");
            polyp.unregister(c.type());
            assertNull(first.node().getParent(), c.name() + ": unregister detaches the node");
            assertNull(polyp.module(c.type()), c.name() + ": unregister empties the registry slot");
            MechanicsModule second = c.install().get();
            assertNotNull(second.node().getParent(), c.name() + ": a fresh install works after unregister");
        }
    }

    /** A caller-supplied parent mounts the system there instead of polyp:root, and unregister detaches it from there. */
    @Test
    void callerSuppliedParentMountsInsteadOfRoot() {
        EventNode<Event> parent = EventNode.all("test:pvp");
        try {
            polyp.unregister(AttackSystem.class);
            polyp.unregister(KnockbackSystem.class);
            polyp.unregister(DamageSystem.class);

            AttackSystem attack = AttackSystem.install(parent);
            KnockbackSystem knockback = KnockbackSystem.install(parent, Knockback.melee());
            DamageSystem damage = DamageSystem.install(parent, Damage.config());

            for (MechanicsModule system : List.of(attack, knockback, damage)) {
                assertSame(parent, system.node().getParent(), "mounted under the caller's node, not the root");
                assertTrue(parent.getChildren().contains(system.node()));
                assertFalse(polyp.root().getChildren().contains(system.node()), "not mounted on polyp:root");
            }

            polyp.unregister(AttackSystem.class);
            assertNull(attack.node().getParent(), "unregister detaches from the caller's node");
            assertFalse(parent.getChildren().contains(attack.node()));
        } finally {
            polyp.unregister(AttackSystem.class);
            polyp.unregister(KnockbackSystem.class);
            polyp.unregister(DamageSystem.class);
            DamageSystem.install(polyp, Damage.config()); // the harness's base trio, back as the other classes expect
            KnockbackSystem.install(polyp, Knockback.melee());
        }
    }

    /** The PvP toggle narrows the one attack system to one instance's scope; other instances keep the install config. */
    @Test
    void pvpToggleScopesToOneInstance() {
        polyp.unregister(AttackSystem.class);
        var attack = AttackSystem.install(polyp, AttackConfig.builder().build());
        var other = flatInstance(null);
        var outsider = new LivingEntity(EntityType.ZOMBIE);
        outsider.setInstance(other, new Pos(0, 64, 0)).join();
        try {
            AttackSystem.setPvpEnabled(other, false);
            assertEquals(Boolean.FALSE,
                    attack.configFor(outsider).enabled.constantOrNull(),
                    "pvp off in the toggled instance");
            assertNotEquals(Boolean.FALSE,
                    attack.configFor(zombie(new Pos(1, 64, 0))).enabled.constantOrNull(),
                    "pvp still on everywhere else");
            AttackSystem.setPvpEnabled(other, true);
            assertEquals(Boolean.TRUE,
                    attack.configFor(outsider).enabled.constantOrNull(),
                    "and back on, live");
        } finally {
            polyp.profiles().setInstance(other, MechanicsKeys.ATTACK, null);
            polyp.unregister(AttackSystem.class);
        }
    }

    /** The node is only half of it: these systems also arm producers, listeners and flags outside it. */
    @Test
    void unregisterReleasesWhatTheInstallArmedOutsideTheNode() {
        polyp.unregister(DamageSystem.class);
        DamageSystem damage = DamageSystem.install(polyp, Damage.config());
        assertFalse(damage.registry().enabledKeys().isEmpty(), "the config's producers start with the install");
        polyp.unregister(DamageSystem.class);
        assertTrue(damage.registry().enabledKeys().isEmpty(), "and stop with it");

        polyp.unregister(FixesSystem.class);
        FixesSystem.install(polyp, FixesConfig.builder().equipmentFix(FixToggleConfig.on()).legacyInventorySlot(FixToggleConfig.on()).build());
        assertTrue(EquipmentSlotsFix.enabled(), "an install-level fix arms server-wide");
        polyp.unregister(FixesSystem.class);
        assertFalse(EquipmentSlotsFix.enabled(), "and disarms on the way out");
        assertFalse(LegacyInventorySlotFix.enabled(), "every install-level fix, not just the first");

        DamageSystem.install(polyp, Damage.config()); // the harness's base trio, back as the other classes expect
    }
}
