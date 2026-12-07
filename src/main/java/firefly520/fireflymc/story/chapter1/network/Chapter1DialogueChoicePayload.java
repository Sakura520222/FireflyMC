package firefly520.fireflymc.story.chapter1.network;

import firefly520.fireflymc.FireflyMCMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Client-to-server packet reporting the player's selected dialogue option in Chapter 1. */
public record Chapter1DialogueChoicePayload(
    String sessionId,
    String nodeId,
    String optionId
) implements CustomPacketPayload {
    public static final Type<Chapter1DialogueChoicePayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(FireflyMCMod.MODID, "ch1_dialogue_choice"));

    public static final StreamCodec<RegistryFriendlyByteBuf, Chapter1DialogueChoicePayload> STREAM_CODEC =
        StreamCodec.of(
            (buf, payload) -> {
                buf.writeUtf(payload.sessionId, 64);
                buf.writeUtf(payload.nodeId, 64);
                buf.writeUtf(payload.optionId, 64);
            },
            buf -> new Chapter1DialogueChoicePayload(
                buf.readUtf(64),
                buf.readUtf(64),
                buf.readUtf(64)
            )
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
