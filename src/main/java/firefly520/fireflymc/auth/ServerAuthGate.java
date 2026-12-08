package firefly520.fireflymc.auth;

import firefly520.fireflymc.ServerConfig;
import firefly520.fireflymc.network.ConfirmRulesPayload;
import firefly520.fireflymc.network.ModHandshakeReplyPayload;
import firefly520.fireflymc.network.PasswordSubmitPayload;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.common.ServerboundClientInformationPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Fail-closed play-phase quarantine, bound to the actual player connection, not a claimed UUID. */
public final class ServerAuthGate {
    private static final Set<ServerGamePacketListenerImpl> AUTHENTICATED = ConcurrentHashMap.newKeySet();

    private ServerAuthGate() {}

    public static boolean isBlocked(ServerPlayer player) {
        return !player.server.isSingleplayer() && ServerConfig.SERVER.playerAuthEnabled.get()
                && !AUTHENTICATED.contains(player.connection);
    }

    public static void verified(ServerPlayer player) {
        AUTHENTICATED.add(player.connection);
    }

    public static void clear(ServerPlayer player) {
        AUTHENTICATED.remove(player.connection);
    }

    /** All gameplay and unknown/modded payloads are denied; only authentication and liveness pass. */
    public static boolean allowedBeforeAuthentication(Packet<?> packet) {
        if (packet instanceof ServerboundCustomPayloadPacket custom) {
            return custom.payload() instanceof ModHandshakeReplyPayload
                    || custom.payload() instanceof PasswordSubmitPayload
                    || custom.payload() instanceof ConfirmRulesPayload;
        }
        return packet instanceof ServerboundKeepAlivePacket
                || packet instanceof ServerboundPongPacket
                || packet instanceof ServerboundAcceptTeleportationPacket
                || packet instanceof ServerboundClientInformationPacket;
    }
}
