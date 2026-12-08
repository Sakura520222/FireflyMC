package firefly520.fireflymc.auth;

import firefly520.fireflymc.network.ConfirmRulesPayload;
import firefly520.fireflymc.network.ModHandshakeReplyPayload;
import firefly520.fireflymc.network.PasswordSubmitPayload;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundSwingPacket;
import net.minecraft.world.InteractionHand;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;

import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ServerAuthGateTest {
    @Test void onlyAuthenticationAndLivenessAreAllowedBeforeVerification() {
        assertTrue(ServerAuthGate.allowedBeforeAuthentication(new ServerboundKeepAlivePacket(1)));
        assertTrue(ServerAuthGate.allowedBeforeAuthentication(new ServerboundCustomPayloadPacket(new PasswordSubmitPayload("123456"))));
        assertTrue(ServerAuthGate.allowedBeforeAuthentication(new ServerboundCustomPayloadPacket(new ModHandshakeReplyPayload("3.1.0"))));
        assertTrue(ServerAuthGate.allowedBeforeAuthentication(new ServerboundCustomPayloadPacket(new ConfirmRulesPayload())));
        assertFalse(ServerAuthGate.allowedBeforeAuthentication(new ServerboundMovePlayerPacket.Pos(1, 2, 3, true)));
        assertFalse(ServerAuthGate.allowedBeforeAuthentication(new ServerboundSwingPacket(InteractionHand.MAIN_HAND)));
        assertFalse(ServerAuthGate.allowedBeforeAuthentication(null));
    }

    @Test void unknownPayloadsAndAllVanillaGameplayPacketClassesHaveNoAllowPath() throws Exception {
        // The gate is deliberately an allowlist, not an enumeration of known dangerous operations.
        // Check the installed production bytecode, including movement/chat/commands/inventory/interactions.
        Set<String> allowedClasses = new HashSet<>();
        try (InputStream input = ServerAuthGate.class.getResourceAsStream("ServerAuthGate.class")) {
            new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    if (!name.equals("allowedBeforeAuthentication")) return null;
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override public void visitTypeInsn(int opcode, String type) {
                            if (opcode == Opcodes.INSTANCEOF) allowedClasses.add(type.substring(type.lastIndexOf('/') + 1));
                        }
                    };
                }
            }, 0);
        }
        assertEquals(Set.of("ServerboundCustomPayloadPacket", "ModHandshakeReplyPayload", "PasswordSubmitPayload",
                "ConfirmRulesPayload", "ServerboundKeepAlivePacket", "ServerboundPongPacket",
                "ServerboundAcceptTeleportationPacket", "ServerboundClientInformationPacket"), allowedClasses);
    }
}
