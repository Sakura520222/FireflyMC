package firefly520.fireflymc.client.relay;

import org.junit.jupiter.api.Test;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class BoundedRelayListenerTest {
    private final List<String> texts = new ArrayList<>();
    private final List<byte[]> binaries = new ArrayList<>();
    private int closes;
    private final BoundedRelayListener listener = new BoundedRelayListener(texts::add, binaries::add, () -> {}, () -> closes++);
    private final FakeSocket socket = new FakeSocket();

    @Test void oversizedTextFragmentsCloseBeforeDeliveryAndStopRequesting() {
        listener.onText(socket, "x".repeat(BoundedRelayListener.MAX_TEXT_CHARS), false);
        listener.onText(socket, "x", true);
        int requests = socket.requests;
        listener.onText(socket, "ignored", true);
        assertEquals(1009, socket.closeStatus);
        assertTrue(socket.aborted);
        assertEquals(1, closes);
        assertTrue(texts.isEmpty());
        assertEquals(requests, socket.requests);
    }

    @Test void oversizedSingleFramesAndFinalBinaryFragmentsAreRejected() {
        listener.onBinary(socket, ByteBuffer.allocate(BoundedRelayListener.MAX_BINARY_BYTES), false);
        listener.onBinary(socket, ByteBuffer.allocate(1), true);
        assertEquals(1009, socket.closeStatus);
        assertTrue(binaries.isEmpty());
        FakeSocket another = new FakeSocket();
        new BoundedRelayListener(texts::add, binaries::add, () -> {}, () -> {})
                .onBinary(another, ByteBuffer.allocate(BoundedRelayListener.MAX_BINARY_BYTES + 1), true);
        assertEquals(1009, another.closeStatus);
    }

    @Test void validBoundaryMessagesResetAndGrowingFinalFragmentIsMerged() {
        listener.onText(socket, "x".repeat(BoundedRelayListener.MAX_TEXT_CHARS), true);
        listener.onText(socket, "ok", true);
        assertEquals(List.of("x".repeat(BoundedRelayListener.MAX_TEXT_CHARS), "ok"), texts);
        listener.onBinary(socket, ByteBuffer.wrap(new byte[]{1}), false);
        byte[] tail = new byte[BoundedRelayListener.MAX_BINARY_BYTES - 1];
        tail[tail.length - 1] = 42;
        listener.onBinary(socket, ByteBuffer.wrap(tail), true);
        assertEquals(BoundedRelayListener.MAX_BINARY_BYTES, binaries.getFirst().length);
        assertEquals(42, binaries.getFirst()[BoundedRelayListener.MAX_BINARY_BYTES - 1]);
        listener.onBinary(socket, ByteBuffer.wrap(new byte[]{2}), true);
        assertArrayEquals(new byte[]{2}, binaries.getLast());
        assertFalse(socket.aborted);
    }

    @Test void newConnectionDoesNotInheritFragmentsAndCloseReleasesState() {
        listener.onText(socket, "partial", false);
        listener.onBinary(socket, ByteBuffer.wrap(new byte[]{1}), false);
        listener.onClose(socket, 1000, "");
        BoundedRelayListener next = new BoundedRelayListener(texts::add, binaries::add, () -> {}, () -> {});
        next.onText(new FakeSocket(), "new", true);
        assertEquals(List.of("new"), texts);
        assertEquals(1, closes);
    }

    private static final class FakeSocket implements WebSocket {
        int closeStatus;
        int requests;
        boolean aborted;
        @Override public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) { return CompletableFuture.completedFuture(this); }
        @Override public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) { return CompletableFuture.completedFuture(this); }
        @Override public CompletableFuture<WebSocket> sendPing(ByteBuffer message) { return CompletableFuture.completedFuture(this); }
        @Override public CompletableFuture<WebSocket> sendPong(ByteBuffer message) { return CompletableFuture.completedFuture(this); }
        @Override public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) { closeStatus = statusCode; return CompletableFuture.completedFuture(this); }
        @Override public void request(long n) { requests += (int) n; }
        @Override public String getSubprotocol() { return ""; }
        @Override public boolean isOutputClosed() { return aborted; }
        @Override public boolean isInputClosed() { return aborted; }
        @Override public void abort() { aborted = true; }
    }
}
