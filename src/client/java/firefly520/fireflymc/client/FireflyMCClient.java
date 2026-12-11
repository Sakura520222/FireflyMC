package firefly520.fireflymc.client;

import firefly520.fireflymc.FireflyMCMod;
import firefly520.fireflymc.network.JoinPayloads;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

public final class FireflyMCClient implements ClientModInitializer {
    private JoinPayloads.ShowRules pendingRules;

    @Override
    public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(JoinPayloads.Handshake.TYPE, (payload, context) -> {
            if (ClientPlayNetworking.canSend(JoinPayloads.HandshakeReply.TYPE)) {
                ClientPlayNetworking.send(new JoinPayloads.HandshakeReply(FireflyMCMod.version()));
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(JoinPayloads.ShowRules.TYPE,
                (payload, context) -> pendingRules = payload);
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (pendingRules != null && client.player != null && client.gui.screen() == null) {
                var rules = pendingRules;
                pendingRules = null;
                client.gui.setScreen(new RulesScreen(rules.confirmationRequired(), rules.text()));
            }
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> pendingRules = null);
        FireflyMCMod.LOGGER.info("Initialized FireflyMC Fabric client {}", FireflyMCMod.version());
    }
}
