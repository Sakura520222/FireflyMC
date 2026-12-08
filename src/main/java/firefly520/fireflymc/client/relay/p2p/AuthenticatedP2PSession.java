package firefly520.fireflymc.client.relay.p2p;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.BitSet;
import java.util.concurrent.atomic.AtomicLong;

/** Directional, session-bound HMAC envelope. Legacy unauthenticated peers must fall back to relay. */
final class AuthenticatedP2PSession {
    private static final int MAGIC = 0x46464132; // FFA2, distinct from legacy data
    private static final int HEADER_SIZE = 12;
    private static final int TAG_SIZE = 32;
    private static final int REPLAY_WINDOW = 1024;
    private static final byte[] PUNCH = "fireflymc-p2p-authenticated-punch-v2".getBytes(StandardCharsets.UTF_8);
    private final byte[] sendKey;
    private final byte[] receiveKey;
    private final AtomicLong outgoing = new AtomicLong();
    private final BitSet seen = new BitSet(REPLAY_WINDOW);
    private long highestReceived;
    private volatile InetSocketAddress peer;

    AuthenticatedP2PSession(P2PJoinInfo info, String role) {
        if (!info.isUsable() || !("host".equals(role) || "guest".equals(role))) {
            throw new IllegalArgumentException("Invalid P2P session");
        }
        byte[] token = info.p2pToken().getBytes(StandardCharsets.UTF_8);
        // Length-prefixed fields avoid ambiguous concatenations; role keys prevent reflection.
        sendKey = key(token, info, role);
        receiveKey = key(token, info, "host".equals(role) ? "guest" : "host");
    }

    byte[] punch() { return PUNCH.clone(); }

    static boolean isPunch(byte[] payload) { return Arrays.equals(PUNCH, payload); }

    InetSocketAddress peer() { return peer; }

    byte[] seal(byte[] payload) {
        if (payload.length > 1300) throw new IllegalArgumentException("P2P packet too large");
        long counter = outgoing.incrementAndGet();
        if (counter <= 0) throw new IllegalStateException("P2P nonce exhausted");
        byte[] packet = ByteBuffer.allocate(HEADER_SIZE + payload.length + TAG_SIZE)
                .putInt(MAGIC).putLong(counter).put(payload).array();
        byte[] tag = hmac(sendKey, packet, packet.length - TAG_SIZE);
        System.arraycopy(tag, 0, packet, packet.length - TAG_SIZE, TAG_SIZE);
        return packet;
    }

    /** Authenticate before ANY peer, replay, liveness, stream, ACK or FIN state is changed. */
    synchronized byte[] receive(InetSocketAddress source, byte[] packet) {
        if (peer != null && !peer.equals(source)) return null;
        if (packet.length < HEADER_SIZE + TAG_SIZE || packet.length > 1344) return null;
        ByteBuffer header = ByteBuffer.wrap(packet);
        if (header.getInt() != MAGIC) return null;
        long counter = header.getLong();
        if (counter <= 0) return null;
        byte[] expected = hmac(receiveKey, packet, packet.length - TAG_SIZE);
        if (!MessageDigest.isEqual(expected, Arrays.copyOfRange(packet, packet.length - TAG_SIZE, packet.length))) return null;
        byte[] payload = Arrays.copyOfRange(packet, HEADER_SIZE, packet.length - TAG_SIZE);
        // No data may select a peer. Only the authenticated handshake can pin an endpoint.
        if (peer == null && !isPunch(payload)) return null;
        if (counter <= highestReceived) {
            long distance = highestReceived - counter;
            if (distance >= REPLAY_WINDOW || seen.get((int) distance)) return null;
            seen.set((int) distance);
        } else {
            long distance = counter - highestReceived;
            BitSet shifted = new BitSet(REPLAY_WINDOW);
            if (distance < REPLAY_WINDOW) {
                for (int bit = seen.nextSetBit(0); bit >= 0 && bit + distance < REPLAY_WINDOW; bit = seen.nextSetBit(bit + 1)) {
                    shifted.set(bit + (int) distance);
                }
            }
            seen.clear();
            seen.or(shifted);
            seen.set(0);
            highestReceived = counter;
        }
        if (peer == null) peer = source;
        return payload;
    }

    private static byte[] key(byte[] token, P2PJoinInfo info, String role) {
        String[] fields = {"fireflymc-p2p-v2", info.roomId(), info.guestSessionId(), info.p2pSessionId(), role};
        int size = 0;
        for (String field : fields) size += 4 + field.getBytes(StandardCharsets.UTF_8).length;
        ByteBuffer context = ByteBuffer.allocate(size);
        for (String field : fields) {
            byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
            context.putInt(bytes.length).put(bytes);
        }
        return hmac(token, context.array(), size);
    }

    private static byte[] hmac(byte[] key, byte[] bytes, int length) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(bytes, 0, length);
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
