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
                ServerAuthenticationGameTests::modifiedClientCannotActUntilPasswordVerification));
    }

    @GameTest(template = "story_empty", batch = "security-authentication", timeoutTicks = 100)
    public static void modifiedClientCannotActUntilPasswordVerification(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        boolean before = ServerConfig.SERVER.playerAuthEnabled.get();
        ServerConfig.SERVER.playerAuthEnabled.set(true);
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
}
