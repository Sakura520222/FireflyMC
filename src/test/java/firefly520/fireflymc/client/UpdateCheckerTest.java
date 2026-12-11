package firefly520.fireflymc.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateCheckerTest {
    @Test
    void stableClientOnlyReceivesNewerStableVersions() {
        assertTrue(UpdateChecker.isNewerStableVersion("3.1.0", "3.0.2"));
        assertFalse(UpdateChecker.isNewerStableVersion("3.1.0", "3.1.0"));
        assertFalse(UpdateChecker.isNewerStableVersion("3.1.0-Beta.1", "3.0.2"));
        assertFalse(UpdateChecker.isNewerStableVersion("4.0.0-Beta.1", "3.1.0"));
        assertFalse(UpdateChecker.isNewerStableVersion("26.4-paper-v4.0.0", "3.1.0"));
    }

    @Test
    void betaClientCanUpgradeToStableWithoutDowngradingOrFollowingOtherPreviews() {
        String beta = "3.1.0-Beta.1";
        assertFalse(UpdateChecker.isNewerStableVersion("3.0.2", beta));
        assertFalse(UpdateChecker.isNewerStableVersion("3.1.0-Beta.2", beta));
        assertTrue(UpdateChecker.isNewerStableVersion("3.1.0", beta));
        assertTrue(UpdateChecker.isNewerStableVersion("3.1.1", beta));
    }
}
