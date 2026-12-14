package com.kodari.aimassist;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.network.chat.Component;

/** Minimal dark GUI: General, Target, Adjustment, Weapon Filter, Display. */
public class AimScreen extends Screen {
    private static final String[] TABS = {"General", "Target", "Adjustment", "Weapon Filter", "Display"};
    private static int tab = 0;

    private boolean capturing;
    private Button bindBtn;

    public AimScreen() { super(Component.literal("Aim Assist")); }

    private int panelWidth() { return Math.min(400, this.width - 20); }

    /** Dark panel with a thin accent line. */
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        int pw = panelWidth();
        int px = (this.width - pw) / 2;
        g.fill(0, 0, this.width, this.height, 0xC0080A0E);
        g.fill(px - 8, 6, px + pw + 8, this.height - 6, 0xF0121419);
        g.fill(px - 8, 6, px + pw + 8, 8, 0xFF4C8DFF);
    }

    @Override
    protected void init() {
        int pw = panelWidth();
        int px = (this.width - pw) / 2;
        int tw = pw / TABS.length;
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            Button b = Button.builder(Component.literal(TABS[i]), x -> { tab = idx; capturing = false; rebuildWidgets(); })
                    .bounds(px + i * tw, 12, tw - 2, 20).build();
            b.active = i != tab;
            addRenderableWidget(b);
        }

        int w = Math.min(260, pw - 20);
        int x = this.width / 2 - w / 2;
        int y = 44;
        switch (tab) {
            case 0 -> general(x, y, w);
            case 1 -> target(x, y, w);
            case 2 -> adjustment(x, y, w);
            case 3 -> weaponFilter(x, y, w);
            default -> display(x, y, w);
        }

        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(x, this.height - 28, w, 20).build());
    }

    // ---------- sections ----------

    private void general(int x, int y, int w) {
        sw(x, y, w, "Aim Assist", AimAssistClient::isEnabled,
                on -> AimAssistClient.setEnabled(Minecraft.getInstance(), on));
        bindBtn = addRenderableWidget(Button.builder(Component.empty(), b -> { capturing = true; refreshBind(); })
                .bounds(x, y + 28, w, 20).build());
        refreshBind();
        sw(x, y + 56, w, "Vertical Aim", () -> AimConfig.vertical, v -> AimConfig.vertical = v);
        addRenderableWidget(Button.builder(viewText(), b -> {
            AimConfig.allAround = !AimConfig.allAround;
            b.setMessage(viewText());
        }).bounds(x, y + 84, w, 20).build());
        note(x, y + 112, w, "Toggle locks the player near your crosshair");
    }

    private void target(int x, int y, int w) {
        addRenderableWidget(Button.builder(partText(), b -> {
            AimConfig.part = (AimConfig.part + 1) % AimConfig.PARTS.length;
            b.setMessage(partText());
        }).bounds(x, y, w, 20).build());
        sw(x, y + 28, w, "Friends Skip", () -> AimConfig.friendsSkip, v -> AimConfig.friendsSkip = v);
        note(x, y + 56, w, "Friends (click a name to toggle)");

        Map<String, String> names = new LinkedHashMap<>();
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null && mc.player != null) {
            for (AbstractClientPlayer p : mc.level.players()) {
                if (p == mc.player) continue;
                String n = p.getName().getString();
                names.put(n.toLowerCase(Locale.ROOT), n);
            }
        }
        for (String f : AimConfig.friends) names.putIfAbsent(f, f);

        int rows = Math.max(1, (this.height - 36 - (y + 84)) / 24);
        int i = 0;
        for (String name : names.values()) {
            if (i >= rows) break;
            addRenderableWidget(Button.builder(friendText(name), b -> {
                AimConfig.setFriend(name, !AimConfig.isFriend(name));
                b.setMessage(friendText(name));
            }).bounds(x, y + 84 + i * 24, w, 20).build());
            i++;
        }
        if (names.isEmpty()) note(x, y + 84, w, "No players nearby");
    }

    private void adjustment(int x, int y, int w) {
        addRenderableWidget(new IntSlider(x, y, w, "Smoothness", 1, 100, AimConfig.smoothness, v -> AimConfig.smoothness = v));
        addRenderableWidget(new IntSlider(x, y + 28, w, "Range (blocks)", 3, 20, AimConfig.range, v -> AimConfig.range = v));
        addRenderableWidget(new IntSlider(x, y + 56, w, "Lock angle (deg)", 5, 90, AimConfig.lockAngle, v -> AimConfig.lockAngle = v));
        note(x, y + 84, w, "Higher smoothness = slower, softer aim");
    }

    private void weaponFilter(int x, int y, int w) {
        sw(x, y, w, "Weapon Filter", () -> AimConfig.weaponOnly, v -> AimConfig.weaponOnly = v);
        note(x, y + 28, w, "Weapons: sword, axe, mace, trident");
        note(x, y + 56, w, "Not weapons: bow, crossbow, spear, rest");
        note(x, y + 84, w, "Non-weapon pauses aim, lock is kept");
    }

    private void display(int x, int y, int w) {
        sw(x, y, w, "Display Text", () -> AimConfig.displayText, v -> AimConfig.displayText = v);
        sw(x, y + 28, w, "Aim Assist Status", () -> AimConfig.showAssist, v -> AimConfig.showAssist = v);
        sw(x, y + 56, w, "Lock Status", () -> AimConfig.showLock, v -> AimConfig.showLock = v);
        sw(x, y + 84, w, "Target Status / Name", () -> AimConfig.showTarget, v -> AimConfig.showTarget = v);
    }

    // ---------- widgets ----------

    private Button sw(int x, int y, int w, String label, BooleanSupplier get, Consumer<Boolean> set) {
        return addRenderableWidget(Button.builder(swText(label, get.getAsBoolean()), b -> {
            set.accept(!get.getAsBoolean());
            b.setMessage(swText(label, get.getAsBoolean()));
        }).bounds(x, y, w, 20).build());
    }

    private static Component swText(String label, boolean on) {
        return Component.literal(label + ": " + (on ? "ON" : "OFF"));
    }

    private void note(int x, int y, int w, String text) {
        Button b = Button.builder(Component.literal(text), c -> {}).bounds(x, y, w, 20).build();
        b.active = false;
        addRenderableWidget(b);
    }

    private static Component partText() {
        return Component.literal("Aim Part: " + AimConfig.PARTS[AimConfig.part]);
    }

    private static Component viewText() {
        return Component.literal("Aim View: " + (AimConfig.allAround ? "All around" : "Front only"));
    }

    private static Component friendText(String name) {
        return Component.literal(name + (AimConfig.isFriend(name) ? "  [FRIEND]" : "  -"));
    }

    private void refreshBind() {
        KeyMapping k = AimAssistClient.toggleKey;
        bindBtn.setMessage(Component.literal(capturing
                ? "Toggle Key: > press a key < (Esc = cancel)"
                : "Toggle Key: " + k.getTranslatedKeyMessage().getString() + " (click to change)"));
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (capturing) {
            if (event.key() != InputConstants.KEY_ESCAPE) {
                try {
                    AimAssistClient.toggleKey.setKey(InputConstants.Type.KEYBOARD.getOrCreate(event.key()));
                    KeyMapping.resetMapping();
                    this.minecraft.options.save();
                } catch (Throwable t) {
                    System.err.println("[aimassist] could not rebind: " + t);
                }
            }
            capturing = false;
            refreshBind();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        AimConfig.save();
        super.onClose();
    }

    private static final class IntSlider extends AbstractSliderButton {
        private final String label;
        private final int min, max;
        private final IntConsumer set;

        IntSlider(int x, int y, int w, String label, int min, int max, int val, IntConsumer set) {
            super(x, y, w, 20, Component.empty(), (double) (val - min) / (max - min));
            this.label = label;
            this.min = min;
            this.max = max;
            this.set = set;
            updateMessage();
        }

        private int cur() { return min + (int) Math.round(this.value * (max - min)); }

        @Override
        protected void updateMessage() {
            if (label == null) return;
            setMessage(Component.literal(label + ": " + cur()));
        }

        @Override
        protected void applyValue() { set.accept(cur()); }
    }
}
