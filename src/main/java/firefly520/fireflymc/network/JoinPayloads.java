package firefly520.fireflymc.network;

import firefly520.fireflymc.FireflyMCMod;
import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public final class JoinPayloads {
    private JoinPayloads() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(Handshake.TYPE, StreamCodec.unit(new Handshake()));
        PayloadTypeRegistry.serverboundPlay().register(HandshakeReply.TYPE, HandshakeReply.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(ShowRules.TYPE, ShowRules.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ConfirmRules.TYPE, StreamCodec.unit(new ConfirmRules()));
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> type(String path) {
        return new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath(FireflyMCMod.MODID, path));
    }

    public record Handshake() implements CustomPacketPayload {
        public static final Type<Handshake> TYPE = JoinPayloads.type("handshake");
        @Override public Type<Handshake> type() { return TYPE; }
    }

    public record HandshakeReply(String version) implements CustomPacketPayload {
        public static final Type<HandshakeReply> TYPE = JoinPayloads.type("handshake_reply");
        private static final StreamCodec<ByteBuf, HandshakeReply> CODEC =
                ByteBufCodecs.stringUtf8(64).map(HandshakeReply::new, HandshakeReply::version);
        @Override public Type<HandshakeReply> type() { return TYPE; }
    }

    public record ShowRules(boolean confirmationRequired, String text) implements CustomPacketPayload {
        public static final Type<ShowRules> TYPE = JoinPayloads.type("show_rules");
        private static final StreamCodec<ByteBuf, ShowRules> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, ShowRules::confirmationRequired,
                ByteBufCodecs.stringUtf8(1000), ShowRules::text, ShowRules::new);
        @Override public Type<ShowRules> type() { return TYPE; }
    }

    public record ConfirmRules() implements CustomPacketPayload {
        public static final Type<ConfirmRules> TYPE = JoinPayloads.type("confirm_rules");
        @Override public Type<ConfirmRules> type() { return TYPE; }
    }
}
