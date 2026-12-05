package com.kodari.aimassist;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.UUID;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/** Aim Assist: toggle locks the player nearest the crosshair until they die. */
public class AimAssistClient implements ClientModInitializer {
    static KeyMapping toggleKey, openKey;

    private static boolean enabled;
    private static boolean paused;      // holding a non-weapon while the Weapon Filter is on
    private static UUID lockId;         // locked player, kept while paused
    private static int tick;
    private static boolean losOk = true; // cached line of sight to the locked player

    private static UUID lastAimId;
    private static double smoothFrac = 0.65;
    private static double fx, fz;        // filtered horizontal position of the target
    private static float velYaw, velPitch;

    @Override
    public void onInitializeClient() {
        AimConfig.load();
        KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("aimassist", "main"));
        toggleKey = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.aimassist.toggle", InputConstants.KEY_G, cat));
        openKey = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.aimassist.open", InputConstants.KEY_RSHIFT, cat));
        ClientTickEvents.END_CLIENT_TICK.register(AimAssistClient::onTick);
    }

    static boolean isEnabled() { return enabled; }

    static void setEnabled(Minecraft mc, boolean on) {
        if (mc.player == null || mc.level == null || on == enabled) return;
        if (on) {
            enabled = true;
            paused = false;
            resetSmooth();
            AbstractClientPlayer t = acquire(mc, mc.player);
            lockId = t == null ? null : t.getUUID();
            losOk = true;
            flash(mc, "Aim Assist: ON");
        } else {
            disable(mc, "OFF");
        }
    }

    /** Turning it off always clears the lock. */
    private static void disable(Minecraft mc, String text) {
        enabled = false;
        paused = false;
        lockId = null;
        resetSmooth();
        flash(mc, "Aim Assist: " + text);
    }

    private static void onTick(Minecraft mc) {
        try {
            while (toggleKey.consumeClick()) setEnabled(mc, !enabled);
            while (openKey.consumeClick()) mc.setScreenAndShow(new AimScreen());
            tick++;
            if (mc.player == null || mc.level == null) {
                enabled = false;
                paused = false;
                lockId = null;
                return;
            }
            if (!enabled) return;
            Player self = mc.player;
            if (self.isDeadOrDying()) { disable(mc, "OFF"); return; }

            AbstractClientPlayer locked = lockId == null ? null : find(mc, lockId);
            if (lockId != null && locked == null) lockId = null;      // left the area
            if (locked != null && locked.isDeadOrDying()) {            // target died: turn off
                disable(mc, "OFF (target died)");
                return;
            }

            paused = AimConfig.weaponOnly && !holdingWeapon(self);
            if (!paused) {
                if (locked != null) {
                    // the ray cast is the costly part, so it only runs every 3rd tick
                    if (tick % 3 == 0) losOk = self.hasLineOfSight(locked);
                    if (self.distanceTo(locked) > AimConfig.range || !losOk || isFriend(locked)) {
                        locked = null;                                 // unlock, stay on
                        lockId = null;
                        resetSmooth();
                    }
                }
                if (locked == null && tick % 2 == 0) {
                    locked = acquire(mc, self);
                    lockId = locked == null ? null : locked.getUUID();
                    losOk = true;
                }
                if (locked != null && mc.mouseHandler.isMouseGrabbed()) aim(self, locked);
            }
            hud(mc, locked);
        } catch (Throwable t) {
            System.err.println("[aimassist] error: " + t);
            t.printStackTrace();
        }
    }

    // ---------- targeting ----------

    private static AbstractClientPlayer find(Minecraft mc, UUID id) {
        for (AbstractClientPlayer p : mc.level.players()) {
            if (p.getUUID().equals(id)) return p;
        }
        return null;
    }

    private static boolean isFriend(Player p) {
        return AimConfig.friendsSkip && !AimConfig.friends.isEmpty()
                && AimConfig.isFriend(p.getName().getString());
    }

    /** The player closest to the crosshair, inside the lock angle, in range and in line of sight. */
    private static AbstractClientPlayer acquire(Minecraft mc, Player self) {
        Vec3 eye = self.getEyePosition();
        Vec3 look = self.getLookAngle();
        double bestDot = Math.cos(Math.toRadians(AimConfig.lockAngle));
        AbstractClientPlayer best = null;
        for (AbstractClientPlayer p : mc.level.players()) {
            if (p == self || !p.isAlive() || p.isSpectator() || isFriend(p)) continue;
            if (self.distanceTo(p) > AimConfig.range) continue;
            Vec3 to = p.getBoundingBox().getCenter().subtract(eye);
            double len = to.length();
            if (len < 1.0E-6) continue;
            double dot = to.dot(look) / len;
            if (dot > bestDot && self.hasLineOfSight(p)) { best = p; bestDot = dot; }
        }
        return best;
    }

    /** Sword, axe, mace and trident are weapons. Bow, crossbow, spear and everything else are not. */
    private static boolean holdingWeapon(Player p) {
        ItemStack s = p.getMainHandItem();
        if (s.isEmpty()) return false;
        String id = s.getItem().getDescriptionId();
        return id.endsWith("_sword") || id.endsWith("_axe") || id.endsWith(".mace") || id.endsWith(".trident");
    }

    // ---------- aiming ----------

    private static void resetSmooth() {
        lastAimId = null;
        velYaw = 0f;
        velPitch = 0f;
    }

    private static final float DEADZONE = 0.15f;
    private static final float VEL_BLEND = 0.55f;

    private static void aim(Player self, Player t) {
        float k = Math.max(0.05f, Math.min(1f, (105 - AimConfig.smoothness) / 100f));
        boolean vert = AimConfig.vertical;

        Vec3 eye = self.getEyePosition();
        double want = desiredFraction(t, self, eye);
        if (!t.getUUID().equals(lastAimId)) {
            lastAimId = t.getUUID();
            smoothFrac = want;
            fx = t.getX();
            fz = t.getZ();
            velYaw = 0f;
            velPitch = 0f;
        }
        smoothFrac += (want - smoothFrac) * (0.10 + 0.10 * k);

        // Other players move in small network steps. Filtering their horizontal position
        // removes that noise (also on laggy servers), so the yaw does not twitch.
        double pf = 0.45 + 0.40 * k;
        fx += (t.getX() - fx) * pf;
        fz += (t.getZ() - fz) * pf;

        double ax = fx - eye.x;
        double az = fz - eye.z;
        float wantYaw = (float) (Math.toDegrees(Math.atan2(az, ax)) - 90.0);
        float dYaw = wrap(wantYaw - self.getYRot());

        // ----- yaw: never overshoots, speeds up gradually, slows down at once -----
        float aYaw = Math.abs(dYaw);
        float stepYaw = 0f;
        if (aYaw >= 0.05f) {
            float frac = 0.10f + 0.65f * k;          // share of the remaining angle turned per tick
            float cap = 3f + 45f * k;
            float accel = 1.0f + 10f * k;
            float cur = Math.signum(velYaw) == Math.signum(dYaw) ? Math.abs(velYaw) : 0f;
            float mag = Math.min(Math.min(aYaw * frac, cap), cur + accel);
            stepYaw = Math.copySign(mag, dYaw);
        }
        velYaw = stepYaw;
        if (stepYaw != 0f) self.setYRot(self.getYRot() + stepYaw);

        // ----- pitch: unchanged -----
        if (!vert) { velPitch = 0f; return; }
        double rx = t.getX() - eye.x;
        double rz = t.getZ() - eye.z;
        double ay = t.getY() + t.getBbHeight() * smoothFrac - eye.y;
        float wantPitch = (float) -Math.toDegrees(Math.atan2(ay, Math.sqrt(rx * rx + rz * rz)));
        float dPitch = wantPitch - self.getXRot();
        if (Math.abs(dPitch) < DEADZONE) { velPitch = 0f; return; }
        float ease = 0.05f + 0.95f * k * k;
        float maxStep = 2f + 38f * k;
        velPitch += (clamp(dPitch * ease, maxStep) - velPitch) * VEL_BLEND;
        velPitch = clamp(velPitch, Math.abs(dPitch));
        self.setXRot(Math.max(-90f, Math.min(90f, self.getXRot() + velPitch)));
    }

    /** Fraction of the target's height to aim at (0 = feet, 1 = top of head). */
    private static double desiredFraction(Player t, Player self, Vec3 eye) {
        double h = Math.max(0.1, t.getBbHeight());
        double headFrac = Math.min(1.0, t.getEyeHeight() / h);
        switch (AimConfig.part) {
            case 0: return headFrac;
            case 1: return 0.65;
            case 2: return 0.05;
            default: {
                Vec3 look = self.getLookAngle();
                double dx = t.getX() - eye.x, dz = t.getZ() - eye.z;
                double best = 0.65, bestDot = -2;
                for (double f = 0.05; f <= headFrac + 0.0001; f += 0.05) {
                    double dy = t.getY() + h * f - eye.y;
                    double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (len < 1.0E-6) continue;
                    double dot = (dx * look.x + dy * look.y + dz * look.z) / len;
                    if (dot > bestDot) { bestDot = dot; best = f; }
                }
                return best;
            }
        }
    }

    private static float wrap(float deg) {
        deg %= 360f;
        if (deg >= 180f) deg -= 360f;
        if (deg < -180f) deg += 360f;
        return deg;
    }

    private static float clamp(float v, float max) { return Math.max(-max, Math.min(max, v)); }

    // ---------- display (above the hotbar) ----------

    private static void flash(Minecraft mc, String text) {
        if (AimConfig.displayText && mc.player != null) {
            mc.player.displayClientMessage(Component.literal(text), true);
        }
    }

    private static void hud(Minecraft mc, AbstractClientPlayer locked) {
        if (!AimConfig.displayText || tick % 5 != 0) return;
        StringBuilder sb = new StringBuilder();
        if (AimConfig.showAssist) sb.append("Aim Assist: ").append(paused ? "PAUSED" : "ON");
        if (AimConfig.showLock) {
            sep(sb);
            sb.append("Lock: ").append(locked == null ? "NONE" : paused ? "HELD" : "LOCKED");
        }
        if (AimConfig.showTarget) {
            sep(sb);
            sb.append("Target: ").append(locked == null ? "none" : locked.getName().getString());
        }
        if (sb.length() > 0) mc.player.displayClientMessage(Component.literal(sb.toString()), true);
    }

    private static void sep(StringBuilder sb) {
        if (sb.length() > 0) sb.append(" | ");
    }
}
