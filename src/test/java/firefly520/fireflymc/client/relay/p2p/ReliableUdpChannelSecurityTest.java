package firefly520.fireflymc.client.relay.p2p;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ReliableUdpChannelSecurityTest {
    @Test void realChannelsRejectForgedFinButTransferAuthenticatedDataInBothDirections() throws Exception {
        var config = com.electronwill.nightconfig.core.CommentedConfig.inMemory();
        firefly520.fireflymc.Config.CLIENT_SPEC.correct(config);
        Class<?> loaded = Class.forName("net.neoforged.fml.config.LoadedConfig");
        var constructor = loaded.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        firefly520.fireflymc.Config.CLIENT_SPEC.acceptConfig((net.neoforged.fml.config.IConfigSpec.ILoadedConfig)
                constructor.newInstance(config, null, null));
        ReliableUdpChannel host = new ReliableUdpChannel();
        ReliableUdpChannel guest = new ReliableUdpChannel();
        try (DatagramSocket attacker = new DatagramSocket()) {
            // Probe credentials intentionally differ; only the private WebSocket-exchanged key is shared.
            var hostInfo = new P2PJoinInfo("room", "guest", "session", "host-probe-token", "127.0.0.2", 31000, 3);
            var guestInfo = new P2PJoinInfo("room", "guest", "session", "guest-probe-token", "127.0.0.2", 31000, 3);
            var hostReady = host.probeAndPunch(hostInfo, List.of(new P2PCandidate("127.0.0.1", guest.localPort())), "host", "private-peer-key");
            var guestReady = guest.probeAndPunch(guestInfo, List.of(new P2PCandidate("127.0.0.1", host.localPort())), "guest", "private-peer-key");
            assertTrue(hostReady.get(5, TimeUnit.SECONDS));
            assertTrue(guestReady.get(5, TimeUnit.SECONDS));
            CountDownLatch delivered = new CountDownLatch(2);
            ByteArrayOutputStream atHost = new ByteArrayOutputStream();
            ByteArrayOutputStream atGuest = new ByteArrayOutputStream();
            host.registerStream(1, sink(atHost, delivered));
            guest.registerStream(1, sink(atGuest, delivered));
            byte[] forgedFin = UdpPacketCodec.fin(1, 100, 100);
            attacker.send(new DatagramPacket(forgedFin, forgedFin.length, new InetSocketAddress("127.0.0.1", host.localPort())));
            byte[] fakePunch = UdpPacketCodec.punch("room", "guest", "guest", "wrong");
            attacker.send(new DatagramPacket(fakePunch, fakePunch.length, new InetSocketAddress("127.0.0.1", host.localPort())));
            host.sendData(1, new byte[]{1, 2, 3}, 3);
            guest.sendData(1, new byte[]{4, 5, 6}, 3);
            assertTrue(delivered.await(5, TimeUnit.SECONDS));
            assertArrayEquals(new byte[]{4, 5, 6}, atHost.toByteArray());
            assertArrayEquals(new byte[]{1, 2, 3}, atGuest.toByteArray());
            assertTrue(host.isRunning());
            assertTrue(guest.isRunning());
            CountDownLatch closed = new CountDownLatch(1);
            host.addCloseHandler(closed::countDown);
            guest.sendFin(1);
            assertTrue(closed.await(3, TimeUnit.SECONDS), "authenticated FIN still works");
        } finally {
            host.close();
            guest.close();
            firefly520.fireflymc.Config.CLIENT_SPEC.acceptConfig(null);
        }
    }

    private OutputStream sink(ByteArrayOutputStream bytes, CountDownLatch delivered) {
        return new OutputStream() {
            @Override public void write(int value) { bytes.write(value); }
            @Override public void write(byte[] value) { bytes.writeBytes(value); delivered.countDown(); }
        };
    }
}
