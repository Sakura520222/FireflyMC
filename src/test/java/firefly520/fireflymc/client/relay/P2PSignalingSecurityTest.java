package firefly520.fireflymc.client.relay;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class P2PSignalingSecurityTest {
    @Test void peerKeyIsForwardedIndependentlyOfRoleSpecificProbeTokenAndRedacted() throws Exception {
        String secret = "P".repeat(43);
        String json = RelayLobbyMessage.p2pOffer("room", "guest", "session", "probe-secret", secret).toJson();
        var parsed = JsonParser.parseString(json).getAsJsonObject();
        assertEquals(secret, parsed.get("p2pPeerKey").getAsString());
        assertEquals("probe-secret", parsed.get("p2pToken").getAsString());
        parsed.addProperty("senderRole", "guest");
        var forwarded = RelayControlMessage.fromJson(parsed.toString());
        assertEquals(secret, forwarded.p2pPeerKey());
        assertEquals("guest", forwarded.senderRole());
        var sanitizer = RelayLobbyWebSocketClient.class.getDeclaredMethod("sanitizeRelayJsonForLog", String.class);
        sanitizer.setAccessible(true);
        String log = (String) sanitizer.invoke(null, parsed.toString());
        assertFalse(log.contains(secret));
        assertFalse(log.contains("probe-secret"));
        assertTrue(log.contains("<hidden>"));
    }
}
