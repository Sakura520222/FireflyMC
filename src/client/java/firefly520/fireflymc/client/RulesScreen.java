package firefly520.fireflymc.client;

import firefly520.fireflymc.network.JoinPayloads;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.FittingMultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.net.URI;

final class RulesScreen extends Screen {
    private static final URI WEBSITE = URI.create("https://mc.firefly520.top");
    private final boolean confirmationRequired;
    private final Component rules;

    RulesScreen(boolean confirmationRequired, String text) {
        super(Component.translatable("fireflymc.rules.title"));
        this.confirmationRequired = confirmationRequired;
        this.rules = text.isBlank() ? Component.translatable("fireflymc.rules.default") : Component.literal(text);
    }

    @Override
    protected void init() {
        int panelWidth = Math.min(420, width - 24);
        int left = (width - panelWidth) / 2;
        addRenderableWidget(new StringWidget((width - font.width(title)) / 2, 10, title, font));
        addRenderableWidget(new FittingMultiLineTextWidget(left, 38, panelWidth, height - 80, rules, font));
        int buttonWidth = Math.min(150, (panelWidth - 8) / 2);
        addRenderableWidget(Button.builder(Component.translatable("fireflymc.rules.website"),
                ConfirmLinkScreen.confirmLink(this, WEBSITE))
                .bounds(width / 2 - buttonWidth - 4, height - 32, buttonWidth, 20).build());
        Component label = confirmationRequired ? Component.translatable("fireflymc.rules.accept") : CommonComponents.GUI_DONE;
        addRenderableWidget(Button.builder(label, button -> {
            if (confirmationRequired && ClientPlayNetworking.canSend(JoinPayloads.ConfirmRules.TYPE)) {
                ClientPlayNetworking.send(new JoinPayloads.ConfirmRules());
            }
            onClose();
        }).bounds(width / 2 + 4, height - 32, buttonWidth, 20).build());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
