package com.kodari.aimassist;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Properties;

public class AimAssistClient implements ClientModInitializer {
    private static final double RANGE = 20.0;

    // ---------- settings ----------
    enum Part {
        HEAD("Head"), BODY("Body"), LEGS("Legs"), FEET("Feet"), CLOSEST("Closest part");
        final String label;
        Part(String label) { this.label = label; }
        Part next() { Part[] a = values(); return a[(ordinal() + 1) % a.length]; }
    }

    static boolean enabled = false;
    static boolean playersOnly = false;
    static int speed = 25; // 5..100
    static Part part = Part.HEAD;

    private static Path cfgFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("aimassist.properties");
    }

    static void load() {
        try {
            Path f = cfgFile();
            if (!Files.exists(f)) return;
            Properties p = new Properties();
            try (InputStream in = Files.newInputStream(f)) { p.load(in); }
            speed = Math.max(5, Math.min(100, Integer.parseInt(p.getProperty("speed", "25"))));
            playersOnly = Boolean.parseBoolean(p.getProperty("playersOnly", "false"));
            part = Part.valueOf(p.getProperty("part", "HEAD"));
        } catch (Exception ignored) {
        }
    }

    static void save() {
        try {
            Properties p = new Properties();
            p.setProperty("speed", String.valueOf(speed));
            p.setProperty("playersOnly", String.valueOf(playersOnly));
            p.setProperty("part", part.name());
            try (OutputStream out = Files.newOutputStream(cfgFile())) { p.store(out, "Aim Assist"); }
        } catch (Exception ignored) {
        }
    }

    // ---------- menu ----------
    static class AimScreen extends Screen {
        private Button enabledBtn, speedLabel, partBtn, playersBtn;

        AimScreen() { super(Component.literal("Aim Assist")); }

        @Override
        protected void init() {
            int cx = this.width / 2;
            int y = this.height / 4;

            Button title = Button.builder(Component.literal("Aim Assist Hub"), b -> {})
                    .bounds(cx - 100, y, 200, 20).build();
            title.active = false;
            addRenderableWidget(title);

            enabledBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
                enabled = !enabled; refresh();
            }).bounds(cx - 100, y + 28, 200, 20).build());

            addRenderableWidget(Button.builder(Component.literal("-"), b -> {
                speed = Math.max(5, speed - 5); refresh();
            }).bounds(cx - 100, y + 56, 40, 20).build());

            speedLabel = addRenderableWidget(Button.builder(Component.empty(), b -> {})
                    .bounds(cx - 58, y + 56, 116, 20).build());
            speedLabel.active = false;

            addRenderableWidget(Button.builder(Component.literal("+"), b -> {
                speed = Math.min(100, speed + 5); refresh();
            }).bounds(cx + 60, y + 56, 40, 20).build());

            partBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
                part = part.next(); refresh();
            }).bounds(cx - 100, y + 84, 200, 20).build());

            playersBtn = addRenderableWidget(Button.builder(Component.empty(), b -> {
                playersOnly = !playersOnly; refresh();
            }).bounds(cx - 100, y + 112, 200, 20).build());

            addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                    .bounds(cx - 100, y + 146, 200, 20).build());

            refresh();
        }

        private void refresh() {
            enabledBtn.setMessage(Component.literal("Aim Assist: " + (enabled ? "ON" : "OFF")));
            speedLabel.setMessage(Component.literal("Speed: " + speed + "%"));
            partBtn.setMessage(Component.literal("Target: " + part.label));
            playersBtn.setMessage(Component.literal("Players only: " + (playersOnly ? "ON" : "OFF")));
        }

        @Override
        public void onClose() {
            save();
            super.onClose();
        }
    }

    // ---------- mod ----------
    private static KeyMapping toggleKey, playersOnlyKey, menuKey;

    @Override
    public void onInitializeClient() {
        load();

        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("aimassist", "main"));

        // 82 = R, 71 = G, 72 = H
        toggleKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.aimassist.toggle", 82, category));
        playersOnlyKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.aimassist.target_players", 71, category));
        menuKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.aimassist.menu", 72, category));

        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private void onTick(Minecraft mc) {
        while (toggleKey.consumeClick()) {
            enabled = !enabled;
            msg(mc, "Aim Assist: " + (enabled ? "ON" : "OFF"));
        }
        while (playersOnlyKey.consumeClick()) {
            playersOnly = !playersOnly;
            save();
            msg(mc, "Target: " + (playersOnly ? "players only" : "all living"));
        }
        while (menuKey.consumeClick()) {
            mc.setScreenAndShow(new AimScreen());
        }

        if (!enabled || mc.player == null || mc.level == null
                || !mc.mouseHandler.isMouseGrabbed()) return;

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

        Vec3 aim = aimPoint(target, self).subtract(eye);
        double horiz = Math.sqrt(aim.x * aim.x + aim.z * aim.z);
        float wantYaw = (float) (Math.toDegrees(Math.atan2(aim.z, aim.x)) - 90.0);
        float wantPitch = (float) -Math.toDegrees(Math.atan2(aim.y, horiz));

        float smoothing = speed / 100f;
        float maxStep = 2f + 38f * smoothing;

        float dYaw = wrap(wantYaw - self.getYRot()) * smoothing;
        float dPitch = (wantPitch - self.getXRot()) * smoothing;

        self.setYRot(self.getYRot() + clamp(dYaw, maxStep));
        self.setXRot(Math.max(-90f, Math.min(90f, self.getXRot() + clamp(dPitch, maxStep))));
    }

    private static Vec3 aimPoint(LivingEntity t, Player self) {
        double h = t.getBbHeight();
        double x = t.getX(), y = t.getY(), z = t.getZ();

        Vec3 head = t.getEyePosition();
        Vec3 body = new Vec3(x, y + h * 0.65, z);
        Vec3 legs = new Vec3(x, y + h * 0.30, z);
        Vec3 feet = new Vec3(x, y + h * 0.05, z);

        switch (part) {
            case HEAD: return head;
            case BODY: return body;
            case LEGS: return legs;
            case FEET: return feet;
            default: {
                Vec3 eye = self.getEyePosition();
                Vec3 look = self.getLookAngle();
                Vec3[] options = {head, body, legs, feet};
                Vec3 best = head;
                double bestDot = -2;
                for (Vec3 p : options) {
                    double dot = p.subtract(eye).normalize().dot(look);
                    if (dot > bestDot) { bestDot = dot; best = p; }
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

    private static float clamp(float v, float max) {
        return Math.max(-max, Math.min(max, v));
    }

    private static void msg(Minecraft mc, String text) {
        if (mc.player != null) mc.player.sendSystemMessage(Component.literal(text));
    }
}
