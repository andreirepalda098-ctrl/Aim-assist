package com.kodari.aimassist;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.UUID;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Aim Assist: toggle locks the player nearest the crosshair.
 * The lock only ends when the target dies or Aim Assist is turned off.
 */
public class AimAssistClient implements ClientModInitializer {
    static KeyMapping toggleKey, openKey;

    /** Aim View "Front only": targets more than this angle away from where you look are not aimed at. */
    private static final double FRONT_COS = Math.cos(Math.toRadians(75.0));

    private static boolean enabled;
    private static boolean paused;                 // holding a non-weapon while the Weapon Filter is on
    private static boolean aimingNow;              // the view is being turned this tick
    private static UUID lockId;                    // locked player, kept for the whole lock
    private static String lockName = "";
    private static AbstractClientPlayer lockedRef; // cached entity of lockId (avoids a player scan every tick)
    private static double lockDistSq;              // last known distance to the locked player
    private static boolean outOfRange;             // range check with hysteresis
    private static int losFails;                   // consecutive failed line-of-sight checks
    private static boolean lockSeen;               // lastL* hold a valid previous position
    private static double lastLx, lastLy, lastLz;  // locked player's position one tick ago
    private static int tick;

    // aim state
    private static volatile AbstractClientPlayer aimTarget; // set every tick, read every frame
    private static UUID lastAimId;
    private static double smoothFrac = 0.65, osf = 0.65;
    private static double px, py, pz, vx, vy, vz;  // smoothed target position and velocity (per tick)
    private static double opx, opy, opz;           // the smoothed position one tick earlier
    private static float velYaw, velPitch;         // current turn speed in degrees per second
    private static long lastFrameNs;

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
        // runs once per rendered frame: the view is turned every frame, like real mouse movement
        HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath("aimassist", "aim"), AimAssistClient::onFrame);
    }

    static boolean isEnabled() { return enabled; }

    static void setEnabled(Minecraft mc, boolean on) {
        if (mc.player == null || mc.level == null || on == enabled) return;
        if (on) {
            enabled = true;
            paused = false;
            aimingNow = false;
            Placer.reset(mc);
            resetSmooth();
            hudText = "";
            AbstractClientPlayer t = acquire(mc, mc.player);
            if (t != null) lock(mc.player, t); else clearLock();
            flash(mc, "Aim Assist: ON");
        } else {
            disable(mc, "OFF");
        }
    }

    /** Turning it off always clears the lock. */
    private static void disable(Minecraft mc, String text) {
        Placer.reset(mc);
        enabled = false;
        paused = false;
        aimingNow = false;
        aimTarget = null;
        clearLock();
        resetSmooth();
        hudText = "";
        flash(mc, "Aim Assist: " + text);
    }

    private static void lock(Player self, AbstractClientPlayer t) {
        lockId = t.getUUID();
        lockName = t.getName().getString();
        lockedRef = t;
        lockDistSq = self.distanceToSqr(t);
        outOfRange = false;
        losFails = 0;
        lockSeen = false;
    }

    private static void clearLock() {
        lockId = null;
        lockedRef = null;
        outOfRange = false;
        losFails = 0;
        lockSeen = false;
    }

    private static void onTick(Minecraft mc) {
        try {
            while (toggleKey.consumeClick()) setEnabled(mc, !enabled);
            while (openKey.consumeClick()) mc.setScreenAndShow(new AimScreen());
            tick++;
            if (mc.player == null || mc.level == null) {
                Placer.reset(mc);
                enabled = false;
                paused = false;
                aimingNow = false;
                aimTarget = null;
                clearLock();
                return;
            }
            if (!enabled) return;
            Player self = mc.player;
            if (self.isDeadOrDying()) { disable(mc, "OFF"); return; }

            AbstractClientPlayer locked = resolveLocked(mc);
            if (lockId != null && locked == null) {
                lockSeen = false;
                // Servers often just remove a dead player. Gone while it was close = it died: turn off.
                // Gone while far away: keep the lock and wait for the player to come back into view.
                double r = AimConfig.range + 2.0;
                if (lockDistSq <= r * r) { disable(mc, "OFF (target died)"); return; }
            }
            if (locked != null) {
                if (locked.isDeadOrDying() || locked.getHealth() <= 0f || locked.isSpectator()) {
                    disable(mc, "OFF (target died)");
                    return;
                }
                // an ender pearl thrown by the locked player, or a long jump in one tick (teleport): turn off
                double jump = 0.0;
                if (lockSeen) {
                    double dx = locked.getX() - lastLx, dy = locked.getY() - lastLy, dz = locked.getZ() - lastLz;
                    jump = dx * dx + dy * dy + dz * dz;
                }
                lastLx = locked.getX();
                lastLy = locked.getY();
                lastLz = locked.getZ();
                lockSeen = true;
                if (jump > 144.0 || (tick % 2 == 0 && pearlFrom(mc, locked))) {
                    disable(mc, "OFF (target pearl)");
                    return;
                }
                lockDistSq = self.distanceToSqr(locked);
            }

            // Web Placer and Drainer: only on the locked player, only while Aim Assist is on
            Placer.tick(mc, self, locked, tick);

            paused = AimConfig.weaponOnly && !holdingWeapon(self);
            boolean canAim = false;
            if (!paused) {
                if (locked != null) {
                    // the lock stays; aiming only pauses while the target is out of range, hidden or out of view
                    if (tick % 2 == 0) losFails = self.hasLineOfSight(locked) ? 0 : losFails + 1;
                    double r = AimConfig.range, in = Math.max(0.0, r - 1.0);
                    if (!outOfRange && lockDistSq > r * r) outOfRange = true;
                    else if (outOfRange && lockDistSq <= in * in) outOfRange = false;
                    canAim = !outOfRange && losFails < 2 && inView(self, locked) && mc.mouseHandler.isMouseGrabbed();
                } else if (lockId == null && tick % 2 == 0) {
                    locked = acquire(mc, self);
                    if (locked != null) {
                        lock(self, locked);
                        canAim = mc.mouseHandler.isMouseGrabbed();
                    }
                }
                if (canAim) track(self, locked);
            }
            aimTarget = canAim ? locked : null;                        // the frame hook turns the view
            aimingNow = canAim;
            if (!canAim) resetSmooth();                                // paused or no target: restart cleanly
            hud(mc);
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
            if (c == null && tick % 5 != 0) return null;               // out of view: look again every 5th tick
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

    /** True while an ender pearl owned by this player is in flight. */
    private static boolean pearlFrom(Minecraft mc, Entity owner) {
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e.getType() == EntityType.ENDER_PEARL && e instanceof Projectile p && p.getOwner() == owner) return true;
        }
        return false;
    }

    private static boolean isFriend(Player p) {
        return AimConfig.friendsSkip && !AimConfig.friends.isEmpty()
                && AimConfig.isFriend(p.getName().getString());
    }

    /** Aim View "Front only": the target must be in front of you (about on screen). */
    private static boolean inView(Player self, Player t) {
        if (AimConfig.allAround) return true;
        Vec3 to = t.getBoundingBox().getCenter().subtract(self.getEyePosition());
        double len = to.length();
        if (len < 1.0E-6) return true;
        return to.dot(self.getLookAngle()) / len > FRONT_COS;
    }

    /**
     * The player closest to the crosshair, in range and in line of sight.
     * Front only: inside the lock angle. All around: any direction, including behind you.
     */
    private static AbstractClientPlayer acquire(Minecraft mc, Player self) {
        Vec3 eye = self.getEyePosition();
        Vec3 look = self.getLookAngle();
        double bestDot = AimConfig.allAround ? -1.1 : Math.cos(Math.toRadians(AimConfig.lockAngle));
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

    static void resetSmooth() {
        lastAimId = null;
        velYaw = 0f;
        velPitch = 0f;
    }

    static float smoothK() {
        return Math.max(0.05f, Math.min(1f, (105 - AimConfig.smoothness) / 100f));
    }

    /**
     * Runs every tick. Tracks the target with an alpha-beta filter, so network position steps
     * (and a moving target) do not move the aim point. Keeps the previous state too, so the
     * frame hook can blend between the two and the aim point never jumps.
     */
    private static void track(Player self, Player t) {
        float k = smoothK();
        Vec3 eye = self.getEyePosition();
        double want = desiredFraction(t, self, eye);
        double mx = t.getX(), my = t.getY(), mz = t.getZ();
        if (!t.getUUID().equals(lastAimId)) {
            lastAimId = t.getUUID();
            px = mx; py = my; pz = mz;
            opx = mx; opy = my; opz = mz;
            vx = 0; vy = 0; vz = 0;
            smoothFrac = want;
            osf = want;
            velYaw = 0f;
            velPitch = 0f;
            return;
        }
        opx = px; opy = py; opz = pz;
        osf = smoothFrac;
        double a = 0.35 + 0.35 * k;
        double b = 2.0 * (2.0 - a) - 4.0 * Math.sqrt(1.0 - a);
        px += vx; py += vy; pz += vz;                                  // predict
        double rx = mx - px, ry = my - py, rz = mz - pz;
        if (rx * rx + ry * ry + rz * rz > 16.0) {                      // jumped: start over
            px = mx; py = my; pz = mz;
            opx = mx; opy = my; opz = mz;
            vx = 0; vy = 0; vz = 0;
        } else {
            px += a * rx; py += a * ry; pz += a * rz;                  // correct
            vx += b * rx; vy += b * ry; vz += b * rz;
        }
        smoothFrac += (want - smoothFrac) * (0.10 + 0.10 * k);
    }

    private static void onFrame(GuiGraphics g, DeltaTracker delta) {
        long now = System.nanoTime();
        float dt = lastFrameNs == 0L ? 0f : (now - lastFrameNs) / 1.0E9f;
        lastFrameNs = now;
        Minecraft mc = Minecraft.getInstance();
        // a Web Placer / Drainer task owns the view until it is done, then the aim takes over again
        if (Placer.busy()) {
            velYaw = 0f;
            velPitch = 0f;
            try {
                Placer.frame(mc, delta.getGameTimeDeltaPartialTick(false), Math.min(dt, 0.1f));
            } catch (Throwable e) {
                System.err.println("[aimassist] placer frame error: " + e);
            }
            return;
        }
        AbstractClientPlayer t = aimTarget;
        if (t == null || !enabled || mc.player == null || mc.level == null || mc.screen != null
                || !mc.mouseHandler.isMouseGrabbed() || t.isRemoved() || dt <= 0f) {
            velYaw = 0f;
            velPitch = 0f;
            return;
        }
        try {
            aimFrame(mc.player, t, delta.getGameTimeDeltaPartialTick(false), Math.min(dt, 0.1f));
        } catch (Throwable e) {
            System.err.println("[aimassist] frame error: " + e);
        }
    }

    /**
     * Runs every rendered frame and turns the view like mouse movement does:
     * 1. the aim point blends the last two tick states, exactly like the renderer, so it moves continuously,
     * 2. the crosshair is only pulled to the edge of a small dead zone inside the hitbox,
     * 3. yaw and pitch move along one straight path, so they arrive together,
     * 4. each step is a share of the remaining angle (time based), so it can never overshoot,
     * 5. speeding up is rate limited, slowing down is immediate.
     */
    private static void aimFrame(Player self, Player t, float pt, float dt) {
        float k = smoothK();
        boolean vert = AimConfig.vertical;

        Vec3 eye = self.getEyePosition(pt);
        double bx = opx + (px - opx) * pt;
        double by = opy + (py - opy) * pt;
        double bz = opz + (pz - opz) * pt;
        double sf = osf + (smoothFrac - osf) * pt;
        double ax = bx - eye.x;
        double az = bz - eye.z;
        double hd = Math.sqrt(ax * ax + az * az);
        double ay = by + t.getBbHeight() * sf - eye.y;
        float wantYaw = (float) (Math.toDegrees(Math.atan2(az, ax)) - 90.0);
        float wantPitch = (float) -Math.toDegrees(Math.atan2(ay, hd));
        float dYaw = wrap(wantYaw - self.getYRot());
        float dPitch = vert ? wantPitch - self.getXRot() : 0f;

        // ----- dead zone: 0.1 block at the target's distance, 0.4..2.5 degrees (well inside the hitbox) -----
        float dist = (float) Math.sqrt(dYaw * dYaw + dPitch * dPitch);
        float dead = (float) Math.max(0.4, Math.min(2.5, Math.toDegrees(Math.atan2(0.1, Math.max(hd, 0.5)))));
        if (dist <= dead) {
            velYaw = 0f;
            velPitch = 0f;
            return;
        }
        float err = dist - dead;                      // aim for the edge of the dead zone
        float keep = err / dist;
        dYaw *= keep;
        dPitch *= keep;

        // ----- share of the remaining angle per frame (same feel as 12..72 percent per 50 ms tick) -----
        float frac = 0.12f + 0.60f * k;
        float tau = (float) (0.05 / -Math.log(1.0 - frac));
        float share = 1f - (float) Math.exp(-dt / tau);
        float sy = dYaw * share;
        float sp = dPitch * share;

        // ----- speed cap (degrees per second) -----
        float cap = (4f + 40f * k) * 20f * dt;
        float mag = (float) Math.sqrt(sy * sy + sp * sp);
        if (mag > cap) {
            float s = cap / mag;
            sy *= s;
            sp *= s;
        }

        // ----- limit speeding up only -----
        float vdy = sy / dt, vdp = sp / dt;
        float dvy = vdy - velYaw, dvp = vdp - velPitch;
        float dv = (float) Math.sqrt(dvy * dvy + dvp * dvp);
        float curSpeed = (float) Math.sqrt(velYaw * velYaw + velPitch * velPitch);
        float newSpeed = (float) Math.sqrt(vdy * vdy + vdp * vdp);
        float maxDv = (1.2f + 10f * k) * 400f * dt;
        if (newSpeed > curSpeed && dv > maxDv) {
            float s = maxDv / dv;
            vdy = velYaw + dvy * s;
            vdp = velPitch + dvp * s;
        }
        velYaw = vdy;
        velPitch = vdp;

        // same call the mouse uses: turns yRot/xRot and their previous values together (0.15 = mouse scale)
        self.turn(vdy * dt / 0.15, vdp * dt / 0.15);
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

    static float wrap(float deg) {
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
    private static void hud(Minecraft mc) {
        if (!AimConfig.displayText || tick % 5 != 0) return;
        StringBuilder sb = new StringBuilder();
        if (AimConfig.showAssist) sb.append("Aim Assist: ").append(paused ? "PAUSED" : "ON");
        if (AimConfig.showLock) {
            sep(sb);
            sb.append("Lock: ").append(lockId == null ? "NONE" : aimingNow ? "LOCKED" : "HELD");
        }
        if (AimConfig.showTarget) {
            sep(sb);
            sb.append("Target: ").append(lockId == null ? "none" : lockName);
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
