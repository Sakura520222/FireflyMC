package firefly520.fireflymc.auth;

import com.mojang.authlib.GameProfile;
import firefly520.fireflymc.FireflyMCMod;
import firefly520.fireflymc.ServerConfig;
import firefly520.fireflymc.network.*;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionHand;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.List;
import java.util.UUID;

/** Real transformed packet listener and player tick checks; no external clients or providers. */
@GameTestHolder("fireflymc")
@PrefixGameTestTemplate(false)
public final class ServerAuthenticationGameTests {
    private ServerAuthenticationGameTests() {}

    /** Isolated namespace for the opt-in security check, without running unrelated optional-Mod suites. */
    @GameTestGenerator
    public static java.util.Collection<TestFunction> securityOnly() {
        if (!Boolean.getBoolean("fireflymc.securityAuthTest")) return List.of();
        return List.of(new TestFunction("security-authentication", "security-authentication-isolated",
                        "fireflymc_security:story_empty", 100, 0, true,
                        ServerAuthenticationGameTests::modifiedClientCannotActUntilPasswordVerification),
                new TestFunction("security-authentication", "security-lockout-reconnect",
                        "fireflymc_security:story_empty", 100, 0, true,
                        ServerAuthenticationGameTests::reconnectingClientsShareServerFailureBudget));
    }

    @GameTest(template = "story_empty", batch = "security-authentication", timeoutTicks = 100)
    public static void modifiedClientCannotActUntilPasswordVerification(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        boolean before = ServerConfig.SERVER.playerAuthEnabled.get();
        ServerConfig.SERVER.playerAuthEnabled.set(true);
        PlayerPasswordManager.getInstance().load(server);
        UUID id = UUID.randomUUID();
        String name = "auth-" + id.toString().substring(0, 8);
        var cookie = new CommonListenerCookie(new GameProfile(id, name), 0,
                ClientInformation.createDefault(), false, ConnectionType.NEOFORGE);
        var player = new ServerPlayer(server, helper.getLevel(), cookie.gameProfile(), cookie.clientInformation());
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        try {
            NetworkRegistry.configureMockConnection(connection);
            server.getPlayerList().placeNewPlayer(connection, player, cookie);
            player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            player.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.MOVEMENT_SPEED, 100));
            helper.assertTrue(ServerAuthGate.isBlocked(player), "fresh connection is quarantined");
            var gameplay = List.of(
                    new ServerboundMovePlayerPacket.Pos(player.getX() + 1, player.getY(), player.getZ(), true),
                    new ServerboundChatCommandPacket("say unauthenticated"),
                    new ServerboundContainerClosePacket(0),
                    new ServerboundSwingPacket(InteractionHand.MAIN_HAND),
                    new ServerboundCustomPayloadPacket(new MusicPlaybackFailedPayload(1, MusicPlaybackFailedPayload.FailureCode.NETWORK_FAILED)));
            for (var packet : gameplay) helper.assertTrue(!player.connection.shouldHandleMessage(packet),
                    "pre-auth packet rejected: " + packet.getClass().getSimpleName());
            player.doTick();
            helper.assertValueEqual(player.getEffect(net.minecraft.world.effect.MobEffects.MOVEMENT_SPEED).getDuration(), 100,
                    "quarantine blocks passive player ticks/pickup");
            double x = player.getX();
            channel.writeInbound(gameplay.getFirst());
            helper.assertTrue(player.getX() == x, "actual Netty dispatch cannot move quarantined player");
            channel.writeInbound(new ServerboundCustomPayloadPacket(new ModHandshakeReplyPayload(FireflyMCMod.VERSION)));
            channel.writeInbound(new ServerboundCustomPayloadPacket(new ConfirmRulesPayload()));
            helper.assertTrue(ServerAuthGate.isBlocked(player), "handshake and rules do not grant password auth");
            channel.writeInbound(new ServerboundCustomPayloadPacket(new PasswordSubmitPayload("123456789")));
            helper.assertTrue(!ServerAuthGate.isBlocked(player), "successful server password opens gate");
            for (var packet : gameplay) helper.assertTrue(player.connection.shouldHandleMessage(packet),
                    "authenticated packet admitted: " + packet.getClass().getSimpleName());
            player.doTick();
            helper.assertTrue(player.getEffect(net.minecraft.world.effect.MobEffects.MOVEMENT_SPEED).getDuration() < 100,
                    "authenticated player ticks normally");
            helper.assertTrue(!PlayerPasswordManager.getInstance().handlePasswordSubmit(player, "123456789"),
                    "no pending session must never report authentication success");
            ServerAuthGate.clear(player);
            PlayerPasswordManager.getInstance().startVerification(player);
            boolean unexpectedlyAccepted = false;
            for (int attempt = 0; attempt < ServerConfig.SERVER.playerAuthMaxAttempts.get(); attempt++) {
                unexpectedlyAccepted |= PlayerPasswordManager.getInstance().handlePasswordSubmit(player, "000000");
            }
            helper.assertTrue(!unexpectedlyAccepted && ServerAuthGate.isBlocked(player),
                    "exhausted attempts and disconnect never grant password authentication");
        } finally {
            ServerAuthGate.clear(player);
            PlayerPasswordManager.getInstance().cleanupPlayer(id);
            PlayerPasswordManager.getInstance().resetPasswordByName(name);
            server.getPlayerList().remove(player);
            ModPayloadHandler.VERIFIED_PLAYERS.remove(id);
            ModPayloadHandler.CONFIRMED_PLAYERS.remove(id);
            ModPayloadHandler.PASSWORD_VERIFIED_PLAYERS.remove(id);
            channel.finishAndReleaseAll();
            ServerConfig.SERVER.playerAuthEnabled.set(before);
        }
        helper.succeed();
    }

    /** Exercise actual manager/login paths, not a cooperative client's local lockout file. */
    @GameTest(template = "story_empty", batch = "security-authentication", timeoutTicks = 100)
    public static void reconnectingClientsShareServerFailureBudget(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var manager = PlayerPasswordManager.getInstance();
        boolean before = ServerConfig.SERVER.playerAuthEnabled.get();
        int attemptsBefore = ServerConfig.SERVER.playerAuthMaxAttempts.get();
        int lockoutBefore = ServerConfig.SERVER.playerAuthLockoutMinutes.get();
        ServerConfig.SERVER.playerAuthEnabled.set(true);
        ServerConfig.SERVER.playerAuthMaxAttempts.set(3);
        ServerConfig.SERVER.playerAuthLockoutMinutes.set(1);
        manager.load(server);
        String name = "limit-" + UUID.randomUUID().toString().substring(0, 8);
        try {
            for (int attempt = 0; attempt < 3; attempt++) {
                var cookie = new CommonListenerCookie(new GameProfile(UUID.randomUUID(), name), 0,
                        ClientInformation.createDefault(), false, ConnectionType.NEOFORGE);
                var player = new ServerPlayer(server, helper.getLevel(), cookie.gameProfile(), cookie.clientInformation());
                var connection = new Connection(PacketFlow.SERVERBOUND);
                var channel = new EmbeddedChannel(connection);
                try {
                    NetworkRegistry.configureMockConnection(connection);
                    server.getPlayerList().placeNewPlayer(connection, player, cookie);
                    if (attempt == 0) {
                        manager.setPassword(player, "123456789");
                        manager.startVerification(player);
                    }
                    helper.assertTrue(manager.isPendingVerification(player.getUUID()), "budget remains before final failure");
                    helper.assertTrue(!manager.handlePasswordSubmit(player, "000000"), "wrong password is rejected");
                    helper.assertTrue(manager.isPendingVerification(player.getUUID()) == (attempt < 2),
                            "one failed guess per reconnect cumulatively exhausts identity budget");
                } finally {
                    manager.cleanupPlayer(player.getUUID());
                    server.getPlayerList().remove(player);
                    channel.finishAndReleaseAll();
                }
            }
            // Reload from disk while locked (equivalent to authentication state after restart).
            manager.load(server);
            for (ConnectionType type : ConnectionType.values()) {
                var cookie = new CommonListenerCookie(new GameProfile(UUID.randomUUID(), name.toUpperCase(java.util.Locale.ROOT)),
                        0, ClientInformation.createDefault(), false, type);
                var player = new ServerPlayer(server, helper.getLevel(), cookie.gameProfile(), cookie.clientInformation());
                var connection = new Connection(PacketFlow.SERVERBOUND);
                var channel = new EmbeddedChannel(connection);
                try {
                    if (type == ConnectionType.NEOFORGE) NetworkRegistry.configureMockConnection(connection);
                    // Do not place vanilla players through unrelated story-sync hooks, which require
                    // mod channels; exercise the real login auth hook directly with a real listener.
                    player.connection = new net.minecraft.server.network.ServerGamePacketListenerImpl(server, connection, player, cookie);
                    firefly520.fireflymc.ModEventHandler.onPlayerLoggedIn(
                            new net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent(player));
                    helper.assertTrue(!manager.checkLoginAllowed(player), "server rejects locked connection type " + type);
                    manager.startVerification(player);
                    helper.assertTrue(!manager.isPendingVerification(player.getUUID()), "locked identity gets no session " + type);
                    helper.assertTrue(!manager.handlePasswordSubmit(player, "123456789"), "correct password cannot bypass active lockout " + type);
                } finally {
                    manager.cleanupPlayer(player.getUUID());
                    server.getPlayerList().remove(player);
                    channel.finishAndReleaseAll();
                }
            }
        } finally {
            manager.resetPasswordByName(name);
            ServerConfig.SERVER.playerAuthEnabled.set(before);
            ServerConfig.SERVER.playerAuthMaxAttempts.set(attemptsBefore);
            ServerConfig.SERVER.playerAuthLockoutMinutes.set(lockoutBefore);
        }
        helper.succeed();
    }
}
