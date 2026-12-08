package firefly520.fireflymc.client.relay;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Host 侧 LAN TCP 桥接。
 */
public class RelayHostBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger(RelayHostBridge.class);
    private static final int STREAM_ID_LENGTH = 36;
    private static final int RELAY_BUFFER_SIZE = 512 * 1024;
    private static final int SOCKET_BUFFER_SIZE = 2 * 1024 * 1024;
    static final int MAX_STREAMS = 32;
    private static final int CONNECT_TIMEOUT_MILLIS = 5000;
    private static final int IDLE_TIMEOUT_MILLIS = 120_000;

    private final int lanPort;
    private final AtomicLong hostToRelayBytes = new AtomicLong(0);
    private final AtomicLong relayToHostBytes = new AtomicLong(0);
    private final ExecutorService executor = new ThreadPoolExecutor(0, MAX_STREAMS, 60, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> {
        Thread thread = new Thread(r, "FireflyMC-Host-Bridge");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, Socket> streamSockets = new ConcurrentHashMap<>();
    private final Semaphore streamSlots = new Semaphore(MAX_STREAMS);
    private final Consumer<RelayLobbyMessage> sendControl;
    private final Function<ByteBuffer, CompletableFuture<?>> sendBinary;
    private volatile boolean stopped;

    public RelayHostBridge(int lanPort) {
        this(lanPort, RelayLobbyWebSocketClient.getInstance()::sendControl,
                RelayLobbyWebSocketClient.getInstance()::sendBinary);
    }

    RelayHostBridge(int lanPort, Consumer<RelayLobbyMessage> sendControl,
                    Function<ByteBuffer, CompletableFuture<?>> sendBinary) {
        this.lanPort = lanPort;
        this.sendControl = sendControl;
        this.sendBinary = sendBinary;
    }

    public synchronized void openStream(String streamId) {
        // Validate the fixed-width wire ID before allocating sockets, tasks or response messages.
        if (stopped || !validStreamId(streamId) || streamSockets.containsKey(streamId)) {
            return;
        }
        if (!streamSlots.tryAcquire()) return;
        Socket socket = new Socket();
        streamSockets.put(streamId, socket); // Reserve connecting IDs too; duplicate opens cannot race.
        try {
            executor.execute(() -> {
                try {
                    socket.connect(new InetSocketAddress("127.0.0.1", lanPort), CONNECT_TIMEOUT_MILLIS);
                    socket.setTcpNoDelay(true);
                    socket.setSoTimeout(IDLE_TIMEOUT_MILLIS);
                    socket.setReceiveBufferSize(SOCKET_BUFFER_SIZE);
                    socket.setSendBufferSize(SOCKET_BUFFER_SIZE);
                    LOGGER.info("[FireflyMC] Host 桥接已连接本地 LAN: streamId={}, port={}", streamId, lanPort);
                    pipeLanToRelay(streamId, socket);
                } catch (IOException e) {
                    LOGGER.warn("[FireflyMC] Host 桥接连接本地 LAN 失败: {}", e.getMessage());
                } finally {
                    // The permit covers connecting, open AND closing workers, not just map entries.
                    closeStream(streamId, socket, "host_local_closed");
                    streamSlots.release();
                }
            });
        } catch (RejectedExecutionException e) {
            closeStream(streamId, socket, "host_busy");
            streamSlots.release();
        }
    }

    private static boolean validStreamId(String streamId) {
        if (streamId == null || streamId.length() != STREAM_ID_LENGTH) return false;
        try {
            return UUID.fromString(streamId).toString().equalsIgnoreCase(streamId);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public boolean handleBinary(byte[] bytes) {
        if (bytes.length <= STREAM_ID_LENGTH) {
            return false;
        }
        String streamId = new String(bytes, 0, STREAM_ID_LENGTH, StandardCharsets.UTF_8);
        Socket socket = streamSockets.get(streamId);
        if (socket == null || socket.isClosed()) {
            LOGGER.debug("[FireflyMC] Host 收到二进制但无对应流: streamId={}, bytes={}", streamId, bytes.length);
            return false;
        }
        try {
            int payloadLen = bytes.length - STREAM_ID_LENGTH;
            OutputStream output = socket.getOutputStream();
            output.write(bytes, STREAM_ID_LENGTH, payloadLen);
            output.flush();
            relayToHostBytes.addAndGet(payloadLen);
            if (payloadLen > 1000) {
                LOGGER.debug("[FireflyMC] Host relay→LAN: {} bytes, total relay→host: {} KB", payloadLen, relayToHostBytes.get() / 1024);
            }
            return true;
        } catch (IOException e) {
            closeStream(streamId, "host_write_failed");
            return false;
        }
    }

    public void closeStream(String streamId, String reason) {
        Socket socket = streamSockets.get(streamId);
        if (socket != null) closeStream(streamId, socket, reason);
    }

    private void closeStream(String streamId, Socket socket, String reason) {
        boolean removed = streamSockets.remove(streamId, socket);
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            if (removed) sendControl.accept(RelayLobbyMessage.streamClose(null, streamId, reason));
        }
    }

    public synchronized void stop() {
        stopped = true;
        streamSockets.keySet().forEach(streamId -> closeStream(streamId, "host_stopped"));
        executor.shutdownNow();
    }

    private void pipeLanToRelay(String streamId, Socket socket) {
        byte[] buffer = new byte[RELAY_BUFFER_SIZE];
        try (InputStream input = socket.getInputStream()) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                byte[] frame = new byte[STREAM_ID_LENGTH + read];
                byte[] streamBytes = streamId.getBytes(StandardCharsets.UTF_8);
                System.arraycopy(streamBytes, 0, frame, 0, STREAM_ID_LENGTH);
                System.arraycopy(buffer, 0, frame, STREAM_ID_LENGTH, read);
                // At most one in-flight frame per stream; a slow relay cannot queue unbounded copies.
                sendBinary.apply(ByteBuffer.wrap(frame)).get(10, TimeUnit.SECONDS);
                hostToRelayBytes.addAndGet(read);
                if (read > 1000) {
                    LOGGER.debug("[FireflyMC] Host LAN→relay: {} bytes, total host→relay: {} KB", read, hostToRelayBytes.get() / 1024);
                }
            }
        } catch (IOException | ExecutionException | TimeoutException e) {
            LOGGER.debug("[FireflyMC] Host LAN 流关闭: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            LOGGER.info("[FireflyMC] Host 流结束: streamId={}, sent {} KB, recv {} KB", streamId, hostToRelayBytes.get() / 1024, relayToHostBytes.get() / 1024);
        }
    }
}
