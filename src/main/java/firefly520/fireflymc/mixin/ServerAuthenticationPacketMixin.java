package firefly520.fireflymc.mixin;

import firefly520.fireflymc.auth.ServerAuthGate;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Checked both at Netty dispatch and again when vanilla schedules a packet on the server thread. */
@Mixin(value = ServerGamePacketListenerImpl.class, remap = false)
public abstract class ServerAuthenticationPacketMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "shouldHandleMessage", at = @At("HEAD"), cancellable = true)
    private void fireflymc$authenticate(Packet<?> packet, CallbackInfoReturnable<Boolean> callback) {
        if (ServerAuthGate.isBlocked(player) && !ServerAuthGate.allowedBeforeAuthentication(packet)) {
            callback.setReturnValue(false);
        }
    }
}
