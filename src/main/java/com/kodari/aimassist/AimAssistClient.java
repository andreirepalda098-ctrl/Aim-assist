package com.kodari.aimassist;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.Comparator;

public class AimAssistClient implements ClientModInitializer {
    private static final double RANGE = 20.0;
    private static final float SMOOTHING = 0.25f;
    private static final float MAX_STEP = 20.0f;

    private static KeyMapping toggleKey;
    private static KeyMapping playersOnlyKey;
    private static boolean enabled = false;
    private static boolean playersOnly = false;

    @Override
    public void onInitializeClient() {
        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("aimassist", "main"));

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.aimassist.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R, category));
        playersOnlyKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.aimassist.target_players", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, category));

        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private void onTick(Minecraft mc) {
        while (toggleKey.consumeClick()) {
            enabled = !enabled;
            msg(mc, "Aim Assist: " + (enabled ? "ON" : "OFF"));
        }
        while (playersOnlyKey.consumeClick()) {
            playersOnly = !playersOnly;
            msg(mc, "Target: " + (playersOnly ? "players only" : "all living"));
        }

        if (!enabled || mc.player == null || mc.level == null || mc.screen != null) return;

        Player self = mc.player;
        Vec3 eye = self.getEyePosition();
        AABB box = self.getBoundingBox().inflate(RANGE);

        LivingEntity target = mc.level.getEntitiesOfClass(LivingEntity.class, box, e ->
                        e != self && e.isAlive() && !e.isSpectator()
                                && (!playersOnly || e instanceof Player)
                                && self.distanceTo(e) <= RANGE
                                && self.hasLineOfSight(e))
                .stream()
                .min(Comparator.comparingDouble(self::distanceToSqr))
                .orElse(null);

        if (target == null) return;

        Vec3 aim = target.getEyePosition().subtract(eye);
        double horiz = Math.sqrt(aim.x * aim.x + aim.z * aim.z);
        float wantYaw = (float) (Math.toDegrees(Math.atan2(aim.z, aim.x)) - 90.0);
        float wantPitch = (float) -Math.toDegrees(Math.atan2(aim.y, horiz));

        float dYaw = wrap(wantYaw - self.getYRot()) * SMOOTHING;
        float dPitch = (wantPitch - self.getXRot()) * SMOOTHING;

        self.setYRot(self.getYRot() + clamp(dYaw));
        self.setXRot(Math.max(-90f, Math.min(90f, self.getXRot() + clamp(dPitch))));
    }

    private static float wrap(float deg) {
        deg %= 360f;
        if (deg >= 180f) deg -= 360f;
        if (deg < -180f) deg += 360f;
        return deg;
    }

    private static float clamp(float v) {
        return Math.max(-MAX_STEP, Math.min(MAX_STEP, v));
    }

    private static void msg(Minecraft mc, String text) {
        if (mc.player != null) mc.player.displayClientMessage(Component.literal(text), true);
    }
                                                          }
