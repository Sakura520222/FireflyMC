package firefly520.fireflymc.client.relay;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** One accumulator pair per transport; check before copying, including the final fragment. */
final class BoundedRelayListener implements WebSocket.Listener {
    static final int MAX_TEXT_CHARS = 256 * 1024;
    // The existing relay protocol sends at most 512 KiB TCP chunks plus a 36-byte stream ID.
    static final int MAX_BINARY_BYTES = 512 * 1024 + 36;
    private final Consumer<String> text;
    private final Consumer<byte[]> binary;
    private final Runnable opened;
    private final Runnable closed;
    private StringBuilder textBuffer = new StringBuilder();
    private ByteBuffer binaryBuffer;
    private boolean terminated;

    BoundedRelayListener(Consumer<String> text, Consumer<byte[]> binary, Runnable opened, Runnable closed) {
        this.text = text;
        this.binary = binary;
        this.opened = opened;
        this.closed = closed;
    }

    @Override public void onOpen(WebSocket socket) {
        opened.run();
        socket.request(1);
    }

    @Override public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
        if (terminated) return CompletableFuture.completedFuture(null);
        if (data.length() > MAX_TEXT_CHARS - textBuffer.length()) return oversized(socket);
        textBuffer.append(data);
        if (last) {
            String message = textBuffer.toString();
            textBuffer = new StringBuilder();
            text.accept(message);
        }
        socket.request(1);
        return CompletableFuture.completedFuture(null);
    }

    @Override public CompletionStage<?> onBinary(WebSocket socket, ByteBuffer data, boolean last) {
        if (terminated) return CompletableFuture.completedFuture(null);
        int size = binaryBuffer == null ? 0 : binaryBuffer.position();
        if (data.remaining() > MAX_BINARY_BYTES - size) return oversized(socket);
        ByteBuffer slice = data.slice();
        byte[] bytes = null;
        if (binaryBuffer == null && last) {
            bytes = new byte[slice.remaining()];
            slice.get(bytes);
        } else {
            int required = size + slice.remaining();
            if (binaryBuffer == null || binaryBuffer.capacity() < required) {
                int capacity = Math.min(MAX_BINARY_BYTES, Math.max(required, Math.max(1024, size * 2)));
                ByteBuffer expanded = ByteBuffer.allocate(capacity);
                if (binaryBuffer != null) expanded.put(binaryBuffer.flip());
                binaryBuffer = expanded;
            }
            binaryBuffer.put(slice);
            if (last) {
                bytes = new byte[binaryBuffer.position()];
                binaryBuffer.flip().get(bytes);
                binaryBuffer = null;
            }
        }
        if (bytes != null) {
            if (bytes.length > 0 && bytes[0] == '{') {
                if (bytes.length > MAX_TEXT_CHARS) return oversized(socket);
                text.accept(new String(bytes, StandardCharsets.UTF_8));
            } else {
                binary.accept(bytes);
            }
        }
        socket.request(1);
        return CompletableFuture.completedFuture(null);
    }

    private CompletionStage<?> oversized(WebSocket socket) {
        terminate();
        try {
            socket.sendClose(1009, "Relay message too large");
        } finally {
            socket.abort(); // Never retain a malicious transport waiting for its closing handshake.
        }
        return CompletableFuture.completedFuture(null);
    }

    private void terminate() {
        if (terminated) return;
        terminated = true;
        textBuffer = new StringBuilder();
        binaryBuffer = null;
        closed.run();
    }

    @Override public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
        terminate();
        return CompletableFuture.completedFuture(null);
    }

    @Override public void onError(WebSocket socket, Throwable error) {
        terminate();
    }
}
