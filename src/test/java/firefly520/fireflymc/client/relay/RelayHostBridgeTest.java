package firefly520.fireflymc.client.relay;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RelayHostBridgeTest {
    @Test void streamFloodAndDuplicateOpensCannotExceedSocketOrWorkerQuota() throws Exception {
        List<Socket> accepted = new ArrayList<>();
        try (ServerSocket lan = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))) {
            lan.setSoTimeout(1000);
            RelayHostBridge bridge = new RelayHostBridge(lan.getLocalPort(), ignored -> {},
                    ignored -> CompletableFuture.completedFuture(null));
            try {
                String first = UUID.randomUUID().toString();
                bridge.openStream("bad");
                bridge.openStream(null);
                bridge.openStream(first);
                for (int i = 0; i < 1000; i++) bridge.openStream(first);
                for (int i = 1; i < RelayHostBridge.MAX_STREAMS; i++) bridge.openStream(UUID.randomUUID().toString());
                for (int i = 0; i < RelayHostBridge.MAX_STREAMS; i++) accepted.add(lan.accept());
                for (int i = 0; i < 1000; i++) bridge.openStream(UUID.randomUUID().toString());
                assertThrows(SocketTimeoutException.class, lan::accept);
                bridge.stop();
                for (Socket socket : accepted) {
                    socket.setSoTimeout(2000);
                    assertEquals(-1, socket.getInputStream().read(), "stop closes active LAN sockets");
                }
                bridge.openStream(UUID.randomUUID().toString());
                assertThrows(SocketTimeoutException.class, lan::accept);
            } finally {
                bridge.stop();
                for (Socket socket : accepted) socket.close();
            }
        }
    }

    @Test void stalledRelayRetainsOnlyOneFramePerWorkerAndStopCleansItUp() throws Exception {
        AtomicInteger sends = new AtomicInteger();
        CountDownLatch firstFrame = new CountDownLatch(1);
        CompletableFuture<Void> blockedSend = new CompletableFuture<>();
        try (ServerSocket lan = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            lan.setSoTimeout(2000);
            RelayHostBridge bridge = new RelayHostBridge(lan.getLocalPort(), ignored -> {}, (ByteBuffer frame) -> {
                sends.incrementAndGet();
                firstFrame.countDown();
                return blockedSend;
            });
            try {
                bridge.openStream(UUID.randomUUID().toString());
                try (Socket socket = lan.accept()) {
                    socket.getOutputStream().write(new byte[8192]);
                    assertTrue(firstFrame.await(2, TimeUnit.SECONDS));
                    socket.getOutputStream().write(new byte[8192]);
                    bridge.stop();
                    assertEquals(1, sends.get(), "the second read cannot queue while the first send is pending");
                }
            } finally {
                bridge.stop();
                blockedSend.complete(null);
            }
        }
    }
}
