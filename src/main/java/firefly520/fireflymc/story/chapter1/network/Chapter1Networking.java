package firefly520.fireflymc.story.chapter1.network;

import firefly520.fireflymc.FireflyMCMod;
import java.util.function.BiConsumer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Optional Chapter 1 dialogue network channel, negotiated independently so
 * {@code ModNetwork.NETWORK_VERSION = "1.5.0"} and existing story snapshot contracts remain intact.
 */
public final class Chapter1Networking {
    public static final String CHANNEL_VERSION = "ch1-1";

    private static volatile BiConsumer<ServerPlayer, Chapter1DialogueChoicePayload> serverChoiceHandler =
        (player, payload) -> {};

    private Chapter1Networking() {}

    public static void setServerChoiceHandler(
        BiConsumer<ServerPlayer, Chapter1DialogueChoicePayload> handler
    ) {
        serverChoiceHandler = handler == null ? (player, payload) -> {} : handler;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar(FireflyMCMod.MODID).versioned(CHANNEL_VERSION).optional();
        registrar.playToClient(
            Chapter1DialogueOpenPayload.TYPE,
            Chapter1DialogueOpenPayload.STREAM_CODEC,
            Chapter1Networking::handleOpenOnClient
        );
        registrar.playToServer(
            Chapter1DialogueChoicePayload.TYPE,
            Chapter1DialogueChoicePayload.STREAM_CODEC,
            Chapter1Networking::handleChoiceOnServer
        );
    }

    public static void sendOpenDialogue(ServerPlayer player, Chapter1DialogueOpenPayload payload) {
        if (player.connection != null && player.connection.hasChannel(Chapter1DialogueOpenPayload.TYPE)) {
            PacketDistributor.sendToPlayer(player, payload);
        }
    }

    private static void handleOpenOnClient(
        Chapter1DialogueOpenPayload payload,
        IPayloadContext context
    ) {
        if (FMLEnvironment.dist != Dist.CLIENT) {
            return;
        }
        context.enqueueWork(() -> {
            try {
                Class.forName("firefly520.fireflymc.client.story.Chapter1DialogueClient")
                    .getMethod("handleDialogueOpen", Chapter1DialogueOpenPayload.class)
                    .invoke(null, payload);
            } catch (ReflectiveOperationException exception) {
                FireflyMCMod.LOGGER.error(
                    "[Chapter1] Failed to dispatch client dialogue window: {}",
                    exception.getClass().getSimpleName()
                );
            }
        });
    }

    private static void handleChoiceOnServer(
        Chapter1DialogueChoicePayload payload,
        IPayloadContext context
    ) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer serverPlayer) {
                serverChoiceHandler.accept(serverPlayer, payload);
            }
        });
    }
}
