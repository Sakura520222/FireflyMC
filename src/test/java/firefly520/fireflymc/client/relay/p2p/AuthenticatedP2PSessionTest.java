package firefly520.fireflymc.client.relay.p2p;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.DatagramSocket;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class AuthenticatedP2PSessionTest {
    private static final InetSocketAddress HOST = new InetSocketAddress("127.0.0.1", 31001);
    private static final InetSocketAddress GUEST = new InetSocketAddress("127.0.0.1", 31002);
    private static final InetSocketAddress ATTACKER = new InetSocketAddress("127.0.0.1", 31003);

    private P2PJoinInfo info(String session, String token) {
        return new P2PJoinInfo("room", "guest", session, token, "127.0.0.1", 31000, 5);
    }

    private AuthenticatedP2PSession session(String role) {
        return new AuthenticatedP2PSession(info("session", "unpredictable-session-token"), role);
    }

    private void handshake(AuthenticatedP2PSession host, AuthenticatedP2PSession guest) {
        assertArrayEquals(guest.punch(), host.receive(GUEST, guest.seal(guest.punch())));
        assertArrayEquals(host.punch(), guest.receive(HOST, host.seal(host.punch())));
    }

    @Test void rejectsLegacyFakePunchAndDataBeforeAuthenticatedHandshake() {
        var host = session("host");
        var guest = session("guest");
        assertNull(host.receive(ATTACKER, UdpPacketCodec.punch("room", "guest", "guest", "wrong")));
        assertNull(host.receive(ATTACKER, UdpPacketCodec.data(1, 1, 0, (byte) 0, new byte[]{1}, 1)));
        assertNull(host.receive(GUEST, guest.seal(UdpPacketCodec.ack(1, 1))));
        assertNull(host.peer());
        handshake(host, guest);
        assertEquals(GUEST, host.peer());
    }

    @Test void wrongTokenSessionAndReflectedRoleCannotSelectPeer() {
        var host = session("host");
        for (var impostor : Arrays.asList(
                new AuthenticatedP2PSession(info("session", "wrong-token"), "guest"),
                new AuthenticatedP2PSession(info("other-session", "unpredictable-session-token"), "guest"),
                session("host"))) {
            assertNull(host.receive(ATTACKER, impostor.seal(impostor.punch())));
            assertNull(host.peer());
        }
        handshake(host, session("guest"));
    }

    @Test void authenticatesEveryHeaderPayloadAckAndFinByteBeforeReplayOrPeerState() {
        var host = session("host");
        var guest = session("guest");
        handshake(host, guest);
        for (byte[] payload : new byte[][] {
                UdpPacketCodec.data(1, 1, 0, (byte) 0, new byte[]{1, 2, 3}, 3),
                UdpPacketCodec.ack(1, 5), UdpPacketCodec.fin(1, 6, 5)}) {
            byte[] valid = guest.seal(payload);
            for (int i = 0; i < valid.length; i++) {
                byte[] corrupt = valid.clone();
                corrupt[i] ^= 1;
                assertNull(host.receive(GUEST, corrupt), "modified byte " + i);
            }
            assertNull(host.receive(ATTACKER, valid));
            assertEquals(GUEST, host.peer());
            assertArrayEquals(payload, host.receive(GUEST, valid));
            assertNull(host.receive(GUEST, valid), "replayed control or data");
        }
    }

    @Test void acceptsReorderingOnceAndDropsPacketsOlderThanBoundedWindow() {
        var host = session("host");
        var guest = session("guest");
        handshake(host, guest);
        byte[] first = guest.seal(UdpPacketCodec.ack(1, 1));
        byte[] second = guest.seal(UdpPacketCodec.ack(1, 2));
        assertNotNull(host.receive(GUEST, second));
        assertNotNull(host.receive(GUEST, first));
        assertNull(host.receive(GUEST, first));
        byte[] old = guest.seal(UdpPacketCodec.ack(1, 3));
        for (int i = 0; i < 1024; i++) assertNotNull(host.receive(GUEST, guest.seal(UdpPacketCodec.ack(1, 4 + i))));
        assertNull(host.receive(GUEST, old));
    }

    @Test void retransmissionGetsFreshEnvelopeWithoutReplayingApplicationSequence() {
        var host = session("host");
        var guest = session("guest");
        handshake(host, guest);
        byte[] data = UdpPacketCodec.data(1, 1, 0, (byte) 0, new byte[]{42}, 1);
        assertArrayEquals(data, host.receive(GUEST, guest.seal(data)));
        // Reliable transport retransmits the inner sequence with a fresh authenticated nonce.
        assertArrayEquals(data, host.receive(GUEST, guest.seal(data)));
    }

    @Test void loopbackDatagramsCannotHijackAnEstablishedPeer() throws Exception {
        var host = session("host");
        var guest = session("guest");
        try (var receiver = new DatagramSocket(0, InetAddress.getLoopbackAddress());
             var sender = new DatagramSocket(0, InetAddress.getLoopbackAddress());
             var attacker = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            receiver.setSoTimeout(2000);
            InetSocketAddress target = (InetSocketAddress) receiver.getLocalSocketAddress();
            InetSocketAddress expectedPeer = (InetSocketAddress) sender.getLocalSocketAddress();
            byte[] handshake = guest.seal(guest.punch());
            sender.send(new DatagramPacket(handshake, handshake.length, target));
            DatagramPacket packet = new DatagramPacket(new byte[1500], 1500);
            receiver.receive(packet);
            assertNotNull(host.receive((InetSocketAddress) packet.getSocketAddress(), Arrays.copyOf(packet.getData(), packet.getLength())));
            byte[] fin = guest.seal(UdpPacketCodec.fin(1, 1, 0));
            attacker.send(new DatagramPacket(fin, fin.length, target));
            receiver.receive(packet);
            assertNull(host.receive((InetSocketAddress) packet.getSocketAddress(), Arrays.copyOf(packet.getData(), packet.getLength())));
            assertEquals(expectedPeer, host.peer());
            sender.send(new DatagramPacket(fin, fin.length, target));
            receiver.receive(packet);
            assertNotNull(host.receive((InetSocketAddress) packet.getSocketAddress(), Arrays.copyOf(packet.getData(), packet.getLength())));
        }
    }
}
