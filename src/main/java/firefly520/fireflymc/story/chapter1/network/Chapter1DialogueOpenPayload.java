package firefly520.fireflymc.story.chapter1.network;

import firefly520.fireflymc.FireflyMCMod;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Server-to-client packet opening or updating Firefly's Chapter 1 option dialogue window. */
public record Chapter1DialogueOpenPayload(
    String sessionId,
    String nodeId,
    Component speakerName,
    List<Component> lines,
    List<OptionEntry> options,
    boolean closeScreen
) implements CustomPacketPayload {
    public static final Type<Chapter1DialogueOpenPayload> TYPE =
        new Type<>(ResourceLocation.fromNamespaceAndPath(FireflyMCMod.MODID, "ch1_dialogue_open"));

    public record OptionEntry(String optionId, Component label, boolean visited) {}

    public static Chapter1DialogueOpenPayload close(String sessionId) {
        return new Chapter1DialogueOpenPayload(
            sessionId,
            "",
            Component.empty(),
            List.of(),
            List.of(),
            true
        );
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, Chapter1DialogueOpenPayload> STREAM_CODEC =
        StreamCodec.of(
            (buf, payload) -> {
                buf.writeUtf(payload.sessionId, 64);
                buf.writeUtf(payload.nodeId, 64);
                ComponentSerialization.STREAM_CODEC.encode(buf, payload.speakerName);
                buf.writeVarInt(payload.lines.size());
                for (Component line : payload.lines) {
                    ComponentSerialization.STREAM_CODEC.encode(buf, line);
                }
                buf.writeVarInt(payload.options.size());
                for (OptionEntry option : payload.options) {
                    buf.writeUtf(option.optionId, 64);
                    ComponentSerialization.STREAM_CODEC.encode(buf, option.label);
                    buf.writeBoolean(option.visited);
                }
                buf.writeBoolean(payload.closeScreen);
            },
            buf -> {
                String sessionId = buf.readUtf(64);
                String nodeId = buf.readUtf(64);
                Component speaker = ComponentSerialization.STREAM_CODEC.decode(buf);
                int lineCount = Math.min(buf.readVarInt(), 16);
                List<Component> lines = new ArrayList<>(lineCount);
                for (int i = 0; i < lineCount; i++) {
                    lines.add(ComponentSerialization.STREAM_CODEC.decode(buf));
                }
                int optionCount = Math.min(buf.readVarInt(), 12);
                List<OptionEntry> options = new ArrayList<>(optionCount);
                for (int i = 0; i < optionCount; i++) {
                    String optionId = buf.readUtf(64);
                    Component label = ComponentSerialization.STREAM_CODEC.decode(buf);
                    boolean visited = buf.readBoolean();
                    options.add(new OptionEntry(optionId, label, visited));
                }
                boolean closeScreen = buf.readBoolean();
                return new Chapter1DialogueOpenPayload(sessionId, nodeId, speaker, lines, options, closeScreen);
            }
        );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
