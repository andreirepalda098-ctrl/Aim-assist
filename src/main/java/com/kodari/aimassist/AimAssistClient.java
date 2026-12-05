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
    private static boolean paused;                 // holding a non-weapon while the Weapon Filter is on
    private static UUID lockId;                    // locked player, kept while paused
    private static AbstractClientPlayer lockedRef; // cached entity of lockId (avoids a player scan every tick)
    private static int losFails;                   // consecutive failed line-of-sight checks
    private static int tick;

    // aim state
    private static UUID lastAimId;
    private static double smoothFrac = 0.65;
    private static double px, py, pz, vx, vy, vz;  // smoothed target position and velocity (per tick)
    private static float lastYawStep, lastPitchStep;

    // display state
    private static String hudText = "";
    private static int hudSent;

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
            hudText = "";
            AbstractClientPlayer t = acquire(mc, mc.player);
            if (t != null) lock(t); else clearLock();
            flash(mc, "Aim Assist: ON");
        } else {
            disable(mc, "OFF");
        }
    }

    /** Turning it off always clears the lock. */
    private static void disable(Minecraft mc, String text) {
        enabled = false;
        paused = false;
        clearLock();
        resetSmooth();
        hudText = "";
        flash(mc, "Aim Assist: " + text);
    }

    private static void lock(AbstractClientPlayer t) {
        lockId = t.getUUID();
        lockedRef = t;
        losFails = 0;
    }

    private static void clearLock() {
        lockId = null;
        lockedRef = null;
        losFails = 0;
    }

    private static void onTick(Minecraft mc) {
        try {
            while (toggleKey.consumeClick()) setEnabled(mc, !enabled);
            while (openKey.consumeClick()) mc.setScreenAndShow(new AimScreen());
            tick++;
            if (mc.player == null || mc.level == null) {
                enabled = false;
                paused = false;
                clearLock();
                return;
            }
            if (!enabled) return;
            Player self = mc.player;
            if (self.isDeadOrDying()) { disable(mc, "OFF"); return; }

            AbstractClientPlayer locked = resolveLocked(mc);
            if (lockId != null && locked == null) clearLock();         // left the area
            if (locked != null && locked.isDeadOrDying()) {            // target died: turn off
                disable(mc, "OFF (target died)");
                return;
            }

            paused = AimConfig.weaponOnly && !holdingWeapon(self);
            boolean aimed = false;
            if (!paused) {
                if (locked != null) {
                    // the ray cast is the costly check, so it runs every 2nd tick and must fail
                    // 4 times in a row before the lock is dropped (no flicker behind edges)
                    if (tick % 2 == 0) losFails = self.hasLineOfSight(locked) ? 0 : losFails + 1;
                    double r = AimConfig.range + 1.0;                  // margin: no flapping at the range edge
                    if (self.distanceToSqr(locked) > r * r || losFails >= 4 || isFriend(locked)) {
                        clearLock();                                   // unlock, stay on
                        locked = null;
                        resetSmooth();
                    }
                }
                if (locked == null && tick % 2 == 0) {
                    locked = acquire(mc, self);
                    if (locked != null) lock(locked);
                }
                if (locked != null && mc.mouseHandler.isMouseGrabbed()) {
                    aim(self, locked);
                    aimed = true;
                }
            }
            if (!aimed) resetSmooth();                                 // paused or no target: restart cleanly
            hud(mc, locked);
        } catch (Throwable t) {
            System.err.println("[aimassist] error: " + t);
            t.printStackTrace();
        }
    }

    // ---------- targeting ----------

    private static AbstractClientPlayer resolveLocked(Minecraft mc) {
        if (lockId == null) return null;
        AbstractClientPlayer c = lockedRef;
        if (c == null || c.isRemoved() || !c.getUUID().equals(lockId)) {
            c = find(mc, lockId);
            lockedRef = c;
        }
        return c;
    }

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
        double r2 = (double) AimConfig.range * AimConfig.range;
        AbstractClientPlayer best = null;
        for (AbstractClientPlayer p : mc.level.players()) {
            if (p == self || !p.isAlive() || p.isSpectator()) continue;
            if (self.distanceToSqr(p) > r2) continue;
            Vec3 to = p.getBoundingBox().getCenter().subtract(eye);
            double len = to.length();
            if (len < 1.0E-6) continue;
            double dot = to.dot(look) / len;
            if (dot > bestDot && !isFriend(p) && self.hasLineOfSight(p)) { best = p; bestDot = dot; }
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
        lastYawStep = 0f;
        lastPitchStep = 0f;
    }

    /**
     * One controller for both axes:
     * 1. the target position is tracked with an alpha-beta filter, so network position steps do not move the aim,
     * 2. the crosshair is only pulled to the edge of a small dead zone around the aim point (no endless micro corrections),
     * 3. yaw and pitch are moved along one straight path by the same step, so they arrive together,
     * 4. each step is a fraction of the remaining angle, so it can never overshoot,
     * 5. speeding up is rate limited (smooth start), slowing down is immediate.
     */
    private static void aim(Player self, Player t) {
        float k = Math.max(0.05f, Math.min(1f, (105 - AimConfig.smoothness) / 100f));
        boolean vert = AimConfig.vertical;

        Vec3 eye = self.getEyePosition();
        double want = desiredFraction(t, self, eye);

        // ----- 1. smoothed target track -----
        double mx = t.getX(), my = t.getY(), mz = t.getZ();
        if (!t.getUUID().equals(lastAimId)) {
            lastAimId = t.getUUID();
            px = mx; py = my; pz = mz;
            vx = 0; vy = 0; vz = 0;
            smoothFrac = want;
            lastYawStep = 0f;
            lastPitchStep = 0f;
        } else {
            double a = 0.35 + 0.35 * k;
            double b = 2.0 * (2.0 - a) - 4.0 * Math.sqrt(1.0 - a);
            px += vx; py += vy; pz += vz;                              // predict
            double rx = mx - px, ry = my - py, rz = mz - pz;
            if (rx * rx + ry * ry + rz * rz > 16.0) {                  // teleported: start over
                px = mx; py = my; pz = mz;
                vx = 0; vy = 0; vz = 0;
            } else {
                px += a * rx; py += a * ry; pz += a * rz;              // correct
                vx += b * rx; vy += b * ry; vz += b * rz;
            }
            smoothFrac += (want - smoothFrac) * (0.10 + 0.10 * k);
        }

        double ax = px - eye.x;
        double az = pz - eye.z;
        double hd = Math.sqrt(ax * ax + az * az);
        double ay = py + t.getBbHeight() * smoothFrac - eye.y;
        float wantYaw = (float) (Math.toDegrees(Math.atan2(az, ax)) - 90.0);
        float wantPitch = (float) -Math.toDegrees(Math.atan2(ay, hd));
        float dYaw = wrap(wantYaw - self.getYRot());
        float dPitch = vert ? wantPitch - self.getXRot() : 0f;

        // ----- 2. dead zone (angle of 0.2 block at the target's distance, 0.4..5 degrees) -----
        float dist = (float) Math.sqrt(dYaw * dYaw + dPitch * dPitch);
        float dead = (float) Math.max(0.4, Math.min(5.0, Math.toDegrees(Math.atan2(0.2, Math.max(hd, 0.5)))));
        if (dist <= dead) {
            lastYawStep = 0f;
            lastPitchStep = 0f;
            return;
        }
        float err = dist - dead;                                       // aim for the edge of the dead zone
        float keep = err / dist;
        dYaw *= keep;
        dPitch *= keep;

        // ----- 3 + 4. same step for both axes, a fraction of the remaining angle -----
        float frac = 0.12f + 0.60f * k;
        float cap = 4f + 40f * k;
        float accel = 1.2f + 10f * k;
        float mag = Math.min(err * frac, cap);
        float sy = dYaw * (mag / err);
        float sp = dPitch * (mag / err);

        // ----- 5. limit speeding up only -----
        float dsy = sy - lastYawStep;
        float dsp = sp - lastPitchStep;
        float dl = (float) Math.sqrt(dsy * dsy + dsp * dsp);
        float curMag = (float) Math.sqrt(lastYawStep * lastYawStep + lastPitchStep * lastPitchStep);
        if (mag > curMag && dl > accel) {
            float s = accel / dl;
            sy = lastYawStep + dsy * s;
            sp = lastPitchStep + dsp * s;
        }

        self.setYRot(self.getYRot() + sy);
        if (vert) self.setXRot(Math.max(-90f, Math.min(90f, self.getXRot() + sp)));
        lastYawStep = sy;
        lastPitchStep = sp;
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

    // ---------- display (above the hotbar) ----------

    private static void flash(Minecraft mc, String text) {
        if (AimConfig.displayText && mc.player != null) {
            mc.player.displayClientMessage(Component.literal(text), true);
        }
    }

    /** Rebuilt every 5th tick, only sent when it changed (or every 2 s to keep it on screen). */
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
        if (sb.length() == 0) return;
        String text = sb.toString();
        if (text.equals(hudText) && tick - hudSent < 40) return;
        hudText = text;
        hudSent = tick;
        mc.player.displayClientMessage(Component.literal(text), true);
    }

    private static void sep(StringBuilder sb) {
        if (sb.length() > 0) sb.append(" | ");
    }
}
