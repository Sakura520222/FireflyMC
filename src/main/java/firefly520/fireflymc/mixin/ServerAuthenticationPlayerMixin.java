package firefly520.fireflymc.mixin;

import firefly520.fireflymc.auth.ServerAuthGate;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Do not tick inventories, movement or automatic pickup while the connection is quarantined. */
@Mixin(value = ServerPlayer.class, remap = false)
public abstract class ServerAuthenticationPlayerMixin {
    @Inject(method = {"tick", "doTick"}, at = @At("HEAD"), cancellable = true)
    private void fireflymc$quarantine(CallbackInfo callback) {
        if (ServerAuthGate.isBlocked((ServerPlayer) (Object) this)) callback.cancel();
    }
}
