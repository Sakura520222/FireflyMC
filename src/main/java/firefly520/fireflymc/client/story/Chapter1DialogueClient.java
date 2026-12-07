package firefly520.fireflymc.client.story;

import firefly520.fireflymc.story.chapter1.network.Chapter1DialogueOpenPayload;
import net.minecraft.client.Minecraft;

/** Client-only dispatcher for Chapter 1 dialogue packets (invoked via reflection from ModNetwork). */
public final class Chapter1DialogueClient {
    private Chapter1DialogueClient() {}

    public static void handleDialogueOpen(Chapter1DialogueOpenPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (payload.closeScreen()) {
            if (mc.screen instanceof Chapter1DialogueScreen) {
                mc.setScreen(null);
            }
            return;
        }
        if (mc.screen instanceof Chapter1DialogueScreen existing) {
            existing.updatePayload(payload);
        } else {
            mc.setScreen(new Chapter1DialogueScreen(payload));
        }
    }
}
