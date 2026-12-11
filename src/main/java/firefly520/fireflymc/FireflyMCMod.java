package firefly520.fireflymc;

import firefly520.fireflymc.kit.StarterKitManager;
import firefly520.fireflymc.network.JoinPayloads;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.util.IdentityHashMap;
import java.util.Map;

public final class FireflyMCMod implements ModInitializer {
    public static final String MODID = "fireflymc";
    public static final Logger LOGGER = LoggerFactory.getLogger(MODID);
    public static String version() {
        return FabricLoader.getInstance().getModContainer(MODID).orElseThrow()
            .getMetadata().getVersion().getFriendlyString();
    }

    private final Map<MinecraftServer, ServerFeatures> servers = new IdentityHashMap<>();

    @Override
    public void onInitialize() {
        JoinPayloads.register();
        StarterKitManager starterKit = new StarterKitManager();

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            var world = server.getWorldPath(LevelResource.ROOT);
            ServerConfig config = ServerConfig.load(world);
            if (config == null || (!server.isDedicatedServer() && !config.enableInSingleplayer())) {
                return;
            }

            // An existing NeoForge claims file requires operator review before new grants are safe.
            String legacyClaims = "fireflymc_starter_kit.json";
            boolean canGrant = config.starterKitEnabled()
                    && Files.notExists(world.resolve(legacyClaims))
                    && Files.notExists(server.getServerDirectory().resolve(legacyClaims));
            if (config.starterKitEnabled() && !canGrant) {
                LOGGER.warn("Found or could not check {}; starter kits are disabled for this world", legacyClaims);
            }
            servers.put(server, new ServerFeatures(config, canGrant ? starterKit : null));
            LOGGER.info("FireflyMC server features started (dedicated={}, starterKit={}, rules={}, cleanup={})",
                    server.isDedicatedServer(), canGrant, config.requireRulesConfirmation(), config.enableItemCleanup());
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(servers::remove);

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerFeatures features = servers.get(server);
            if (features != null) {
                features.join(handler);
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerFeatures features = servers.get(server);
            if (features != null) {
                features.leave(handler);
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(JoinPayloads.HandshakeReply.TYPE, (payload, context) -> {
            ServerFeatures features = servers.get(context.server());
            if (features != null) {
                features.verify(context.player(), payload.version());
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(JoinPayloads.ConfirmRules.TYPE, (payload, context) -> {
            ServerFeatures features = servers.get(context.server());
            if (features != null) {
                features.confirm(context.player());
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ServerFeatures features = servers.get(server);
            if (features != null) {
                features.tick(server);
            }
        });
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (!(entity instanceof ServerPlayer player)) {
                return true;
            }
            ServerFeatures features = servers.get(player.level().getServer());
            return features == null || !features.protects(player);
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> dispatcher.register(
                Commands.literal(MODID)
                        .then(Commands.literal("rules").executes(context -> {
                            var source = context.getSource();
                            ServerFeatures features = servers.get(source.getServer());
                            if (features == null || !features.showRules(source.getPlayerOrException())) {
                                source.sendFailure(Component.translatable("fireflymc.rules.unavailable"));
                                return 0;
                            }
                            return 1;
                        }))
                        .then(Commands.literal("cleanup")
                                .requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
                                .then(Commands.literal("now").executes(context -> {
                                    var source = context.getSource();
                                    ServerFeatures features = servers.get(source.getServer());
                                    if (features == null || !features.cleanupEnabled()) {
                                        source.sendFailure(Component.translatable("fireflymc.cleanup.unavailable"));
                                        return 0;
                                    }
                                    int count = ItemCleanupManager.removeItems(source.getServer());
                                    source.sendSuccess(() -> Component.translatable("fireflymc.cleanup.result", count), false);
                                    return count;
                                })))));
        LOGGER.info("Initialized FireflyMC Fabric {}", version());
    }
}
