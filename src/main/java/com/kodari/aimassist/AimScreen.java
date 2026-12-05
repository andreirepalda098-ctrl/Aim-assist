package com.kodari.aimassist;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Placeholder, replaced by the full GUI in stage 7. */
public class AimScreen extends Screen {
    public AimScreen() { super(Component.literal("Aim Assist")); }

    @Override
    protected void init() {
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                .bounds(this.width / 2 - 50, this.height / 2 - 10, 100, 20).build());
    }
}
