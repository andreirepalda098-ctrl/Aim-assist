package com.kodari.aimassist;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Web Placer and Drainer. Both only act on the player locked by Aim Assist and only while it is on.
 * A task turns the view to the spot, uses the item with normal interaction reach, switches back to the
 * previous hotbar slot and hands the view back to the aim.
 */
final class Placer {
    private Placer() {}

    private static final double REACH = 4.5;   // normal block interaction reach
    private static final int SCAN_R = 5;       // blocks around the target watched for new water

    // running task
    private static boolean active, useBucket, arrived;
    private static BlockPos target;            // block that gets the web / the water source to collect
    private static BlockHitResult plan;        // web: face of the support block that is clicked
    private static Vec3 aim;                   // point the view is turned to
    private static int slot, prevSlot, age;

    private static int lastSel = -1;           // selected hotbar slot one tick ago

    // drainer
    private static boolean watching;           // the locked player held a water bucket recently
    private static int windowEnd;
    private static final Set<Long> known = new HashSet<>();   // water sources already seen

    static boolean busy() { return active; }

    static void reset(Minecraft mc) {
        if (active && mc.player != null) restoreSlot(mc.player.getInventory());
        active = false;
        arrived = false;
        watching = false;
        known.clear();
        lastSel = -1;
    }

    /** Runs every tick while Aim Assist is on. */
    static void tick(Minecraft mc, Player self, AbstractClientPlayer lock, int tick) {
        if (mc.level == null || mc.gameMode == null) return;
        Inventory inv = self.getInventory();
        if (lock == null) {
            if (active) finish(inv);
            watching = false;
            known.clear();
            lastSel = inv.getSelectedSlot();
            return;
        }
        if (active) {
            advance(mc, self, inv);
            lastSel = inv.getSelectedSlot();
            return;
        }
        int sel = inv.getSelectedSlot();
        if (mc.screen == null) {
            // Web Placer: the hotbar number key of a slot holding cobweb was pressed
            if (lastSel >= 0 && sel != lastSel && sel < 9 && mc.options.keyHotbarSlots[sel].isDown()
                    && inv.getItem(sel).is(Items.COBWEB)) {
                BlockPos feet = BlockPos.containing(lock.getX(), lock.getY() + 0.1, lock.getZ());
                if (!startWeb(mc, self, feet, sel, lastSel)) flash(mc, "Web: cannot place at the target's feet");
            } else if (tick % 2 == 0) {
                drainer(mc, self, lock, inv, tick);
            }
        }
        lastSel = inv.getSelectedSlot();
    }

    // ---------- Web Placer ----------

    private static boolean startWeb(Minecraft mc, Player self, BlockPos pos, int webSlot, int prev) {
        BlockState st = mc.level.getBlockState(pos);
        if (!st.canBeReplaced() || st.is(Blocks.COBWEB)) return false;
        BlockHitResult hit = face(mc.level, self, pos);
        if (hit == null) return false;
        begin(false, pos, hit, hit.getLocation(), webSlot, prev);
        return true;
    }

    /** A solid neighbour of pos whose face (within reach) can be clicked to put a block into pos. */
    private static BlockHitResult face(Level level, Player self, BlockPos pos) {
        Vec3 eye = self.getEyePosition();
        Direction[] order = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
        BlockHitResult best = null;
        double bestD = Double.MAX_VALUE;
        for (Direction d : order) {
            BlockPos n = pos.relative(d);
            BlockState st = level.getBlockState(n);
            if (st.isAir() || !st.getFluidState().isEmpty() || st.canBeReplaced()) continue;
            Direction c = d.getOpposite();                       // the face of n that touches pos
            // point on that face, on the side of the player so the line to it does not cross the target
            double x = c.getAxis() == Direction.Axis.X ? n.getX() + (c == Direction.EAST ? 1 : 0)
                    : Mth.clamp(eye.x, n.getX() + 0.12, n.getX() + 0.88);
            double y = c.getAxis() == Direction.Axis.Y ? n.getY() + (c == Direction.UP ? 1 : 0)
                    : Mth.clamp(eye.y, n.getY() + 0.12, n.getY() + 0.88);
            double z = c.getAxis() == Direction.Axis.Z ? n.getZ() + (c == Direction.SOUTH ? 1 : 0)
                    : Mth.clamp(eye.z, n.getZ() + 0.12, n.getZ() + 0.88);
            Vec3 p = new Vec3(x, y, z);
            double dist = p.distanceTo(eye);
            if (dist <= REACH && dist < bestD) {
                bestD = dist;
                best = new BlockHitResult(p, c, n, false);
            }
        }
        return best;
    }

    // ---------- Drainer ----------

    private static void drainer(Minecraft mc, Player self, AbstractClientPlayer lock, Inventory inv, int tick) {
        boolean holding = lock.getMainHandItem().is(Items.WATER_BUCKET) || lock.getOffhandItem().is(Items.WATER_BUCKET);
        if (holding) {
            if (!watching) {                                     // start of a window: remember the water that is already there
                watching = true;
                known.clear();
                scan(mc, lock, self, false);
            }
            windowEnd = tick + 40;                               // keep watching 2 s after the bucket is put away
        } else if (watching && tick > windowEnd) {
            watching = false;
            known.clear();
        }
        if (!watching) return;

        BlockPos w = scan(mc, lock, self, true);
        if (w == null) return;
        int bucket = hotbar(inv, Items.BUCKET);
        int web = hotbar(inv, Items.COBWEB);
        Vec3 eye = self.getEyePosition();
        Vec3 top = new Vec3(w.getX() + 0.5, w.getY() + 0.7, w.getZ() + 0.5);
        if (bucket >= 0 && eye.distanceTo(top) <= REACH) {       // bucket first
            switchTo(inv, bucket);
            begin(true, w, null, top, bucket, inv.getSelectedSlot());
            return;
        }
        if (web >= 0) {                                          // web as backup
            BlockHitResult hit = face(mc.level, self, w);
            if (hit != null) {
                switchTo(inv, web);
                begin(false, w, hit, hit.getLocation(), web, inv.getSelectedSlot());
                return;
            }
        }
        known.remove(w.asLong());                                // out of reach now: look again next scan
    }

    /** Water source that appeared near the locked player (not in the known set), the one closest to us. */
    private static BlockPos scan(Minecraft mc, AbstractClientPlayer lock, Player self, boolean report) {
        BlockPos c = lock.blockPosition();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (int dx = -SCAN_R; dx <= SCAN_R; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -SCAN_R; dz <= SCAN_R; dz++) {
                    p.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
                    var fs = mc.level.getFluidState(p);
                    if (fs.isEmpty() || !fs.is(FluidTags.WATER) || !fs.isSource()) continue;
                    if (known.add(p.asLong()) && report) {
                        double d = self.distanceToSqr(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5);
                        if (d < bestD) {
                            bestD = d;
                            best = p.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    // ---------- task ----------

    private static void begin(boolean bucket, BlockPos pos, BlockHitResult hit, Vec3 look, int s, int prev) {
        active = true;
        useBucket = bucket;
        target = pos;
        plan = hit;
        aim = look;
        slot = s;
        prevSlot = prev;
        age = 0;
        arrived = false;
    }

    private static void advance(Minecraft mc, Player self, Inventory inv) {
        age++;
        if (age > 30 || !AimAssistClient.isEnabled() || mc.player == null) { finish(inv); return; }
        if (inv.getSelectedSlot() != slot) inv.setSelectedSlot(slot);
        if (!arrived || age < 2) return;                         // wait for the view and the slot packet

        if (useBucket) {
            if (!mc.level.getFluidState(target).isSource()) { finish(inv); return; }
            Vec3 eye = self.getEyePosition();
            Vec3 end = eye.add(self.getLookAngle().scale(REACH));
            BlockHitResult hr = mc.level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE,
                    ClipContext.Fluid.SOURCE_ONLY, self));
            if (hr.getType() == HitResult.Type.BLOCK && hr.getBlockPos().equals(target)) {
                InteractionResult r = mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND);
                if (r.consumesAction()) mc.player.swing(InteractionHand.MAIN_HAND);
                finish(inv);
            }
        } else {
            BlockState st = mc.level.getBlockState(target);
            if (st.canBeReplaced() && !st.is(Blocks.COBWEB)) {
                InteractionResult r = mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, plan);
                if (r.consumesAction()) mc.player.swing(InteractionHand.MAIN_HAND);
            }
            finish(inv);
        }
    }

    private static void finish(Inventory inv) {
        restoreSlot(inv);
        active = false;
        arrived = false;
        if (target != null) known.remove(target.asLong());
        AimAssistClient.resetSmooth();                           // the aim glides back to the target
    }

    private static void restoreSlot(Inventory inv) {
        if (prevSlot >= 0 && prevSlot < 9 && inv.getSelectedSlot() != prevSlot) inv.setSelectedSlot(prevSlot);
    }

    /** Runs every frame while a task is active: turns the view to the spot without overshoot. */
    static void frame(Minecraft mc, float pt, float dt) {
        Player self = mc.player;
        if (!active || self == null || aim == null || dt <= 0f) return;
        if (mc.screen != null || !mc.mouseHandler.isMouseGrabbed()) { arrived = false; return; }
        Vec3 eye = self.getEyePosition(pt);
        double ax = aim.x - eye.x, ay = aim.y - eye.y, az = aim.z - eye.z;
        double hd = Math.sqrt(ax * ax + az * az);
        float wantYaw = (float) (Math.toDegrees(Math.atan2(az, ax)) - 90.0);
        float wantPitch = (float) -Math.toDegrees(Math.atan2(ay, hd));
        float dYaw = AimAssistClient.wrap(wantYaw - self.getYRot());
        float dPitch = wantPitch - self.getXRot();
        float dist = (float) Math.sqrt(dYaw * dYaw + dPitch * dPitch);
        arrived = dist <= 0.8f;
        if (arrived) return;
        float k = AimAssistClient.smoothK();
        float tau = 0.035f + 0.05f * (1f - k);
        float share = 1f - (float) Math.exp(-dt / tau);
        float sy = dYaw * share, sp = dPitch * share;
        float cap = 1200f * dt;
        float mag = (float) Math.sqrt(sy * sy + sp * sp);
        if (mag > cap) {
            float s = cap / mag;
            sy *= s;
            sp *= s;
        }
        self.turn(sy / 0.15, sp / 0.15);
    }

    // ---------- helpers ----------

    private static int hotbar(Inventory inv, Item item) {
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).is(item)) return i;
        }
        return -1;
    }

    private static void switchTo(Inventory inv, int s) {
        if (inv.getSelectedSlot() != s) inv.setSelectedSlot(s);
    }

    private static void flash(Minecraft mc, String text) {
        if (AimConfig.displayText && mc.player != null) {
            mc.player.displayClientMessage(Component.literal(text), true);
        }
    }
}
