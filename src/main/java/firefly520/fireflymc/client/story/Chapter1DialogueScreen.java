package firefly520.fireflymc.client.story;

import firefly520.fireflymc.story.chapter1.Chapter1DialogueService;
import firefly520.fireflymc.story.chapter1.network.Chapter1DialogueChoicePayload;
import firefly520.fireflymc.story.chapter1.network.Chapter1DialogueOpenPayload;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

/**
 * Client-side Chapter 1 branching dialogue screen for Firefly.
 *
 * <p>Uses {@link OwoDialogueUiBridge} to render with native {@code owo-lib} components when
 * {@code owo-lib} is present in the modpack, and seamlessly falls back to vanilla Minecraft
 * widgets in vanilla development environments.</p>
 */
public final class Chapter1DialogueScreen extends Screen {
    private Chapter1DialogueOpenPayload payload;
    @Nullable
    private OwoDialogueUiBridge.Handle owoHandle;
    private final List<FormattedCharSequence> wrappedLines = new ArrayList<>();
    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;
    private boolean selectionSent;

    public Chapter1DialogueScreen(Chapter1DialogueOpenPayload payload) {
        super(Component.translatable("story.fireflymc.chapter1.dialogue.title"));
        this.payload = payload;
    }

    public void updatePayload(Chapter1DialogueOpenPayload updated) {
        this.payload = updated;
        this.selectionSent = false;
        rebuildWidgets();
    }

    @Override
    protected void init() {
        disposeOwo();
        wrappedLines.clear();
        owoHandle = OwoDialogueUiBridge.tryMount(this, payload, this.width, this::sendChoice).orElse(null);
        if (owoHandle != null) {
            return;
        }

        // Vanilla fallback layout when owo-lib is not loaded
        panelWidth = Math.clamp(this.width - 48, 260, 360);
        int textWidth = panelWidth - 28;
        for (Component line : payload.lines()) {
            wrappedLines.addAll(this.font.split(line, textWidth));
        }
        int lineBlockHeight = wrappedLines.size() * (this.font.lineHeight + 2);
        int buttonBlockHeight = payload.options().size() * 24;
        panelHeight = 28 + lineBlockHeight + 12 + buttonBlockHeight + 16;
        panelLeft = (this.width - panelWidth) / 2;
        panelTop = Math.max(16, (this.height - panelHeight) / 2);

        int btnY = panelTop + 28 + lineBlockHeight + 10;
        for (Chapter1DialogueOpenPayload.OptionEntry option : payload.options()) {
            Component label = option.visited()
                ? option.label().copy().withStyle(ChatFormatting.GRAY)
                : option.label();
            this.addRenderableWidget(
                Button.builder(label, btn -> sendChoice(option.optionId()))
                    .bounds(panelLeft + 14, btnY, panelWidth - 28, 20)
                    .build()
            );
            btnY += 24;
        }
    }

    private void sendChoice(String optionId) {
        if (selectionSent) {
            return;
        }
        selectionSent = true;
        PacketDistributor.sendToServer(
            new Chapter1DialogueChoicePayload(payload.sessionId(), payload.nodeId(), optionId)
        );
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (owoHandle != null) {
            owoHandle.render(graphics, mouseX, mouseY, partialTick);
            return;
        }
        this.renderBackground(graphics, mouseX, mouseY, partialTick);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xD8141A22);
        graphics.renderOutline(panelLeft, panelTop, panelWidth, panelHeight, 0xFF8EEDE2);
        Component speaker = payload.speakerName().copy().withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD);
        graphics.drawString(this.font, speaker, panelLeft + 14, panelTop + 10, 0x8EEDE2, true);
        int y = panelTop + 26;
        for (FormattedCharSequence line : wrappedLines) {
            graphics.drawString(this.font, line, panelLeft + 14, y, 0xF0F4F8, false);
            y += this.font.lineHeight + 2;
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (owoHandle != null && owoHandle.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (owoHandle != null && owoHandle.mouseReleased(mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (owoHandle != null && owoHandle.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (owoHandle != null && owoHandle.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        disposeOwo();
        if (!selectionSent) {
            selectionSent = true;
            PacketDistributor.sendToServer(
                new Chapter1DialogueChoicePayload(
                    payload.sessionId(),
                    payload.nodeId(),
                    Chapter1DialogueService.OPT_CLOSE
                )
            );
        }
        super.onClose();
    }

    @Override
    public void removed() {
        disposeOwo();
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void disposeOwo() {
        if (owoHandle != null) {
            owoHandle.dispose();
            owoHandle = null;
        }
    }
}
