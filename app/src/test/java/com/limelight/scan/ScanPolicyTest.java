package com.limelight.scan;

import org.junit.Test;
import java.io.IOException;
import static com.limelight.scan.ScanPolicy.*;
import static org.junit.Assert.*;

public class ScanPolicyTest {
    private int state;
    private boolean location = true;
    private boolean failLocation;
    private int writes;

    private final ScanPolicy policy = new ScanPolicy(args -> {
        String command = String.join(" ", args);
        if (command.equals("dumpsys package " + PACKAGE))
            return "  User 0: installed=true enabled=" + state + " instant=false\n    User 0: enabled=0";
        if (command.equals("pm list packages -e --user 0 " + PACKAGE)) return "package:" + PACKAGE;
        if (command.equals("cmd location is-location-enabled --user 0")) return Boolean.toString(location);
        writes++;
        if (command.equals("pm disable-user --user 0 " + PACKAGE)) state = 3;
        else if (command.equals("pm default-state --user 0 " + PACKAGE)) state = 0;
        else if (command.equals("pm enable --user 0 " + PACKAGE)) state = 1;
        else if (command.startsWith("cmd location set-location-enabled ")) {
            if (failLocation) throw new IOException("denied");
            location = Boolean.parseBoolean(args[3]);
        } else fail(command);
        return "";
    });

    @Test public void roundTripsOnlyOptedInSettings() throws Exception {
        for (int original : new int[]{0, 1, 2, 3, 4}) {
            for (boolean enabled : new boolean[]{false, true}) {
                for (int mask = 0; mask < 4; mask++) {
                    location = enabled;
                    state = original;
                    int plan = policy.plan(mask);
                    policy.apply(plan);
                    assertEquals(original < 2 && (mask & SAMSUNG) != 0 ? 3 : original, state);
                    assertEquals(enabled && (mask & LOCATION) == 0, location);
                    assertEquals(0, policy.restore(plan));
                    assertEquals(original, state);
                    assertEquals(enabled, location);
                    int previous = writes;
                    assertEquals(0, policy.restore(plan));
                    assertEquals(previous, writes);
                }
            }
        }
    }

    @Test public void locationFailureDoesNotPreventPackageRecovery() throws Exception {
        int plan = policy.plan(SAMSUNG | LOCATION);
        policy.apply(plan);
        failLocation = true;
        assertEquals(LOCATION, policy.restore(plan));
        assertEquals(0, state);
        failLocation = false;
        assertEquals(0, policy.restore(LOCATION));
        assertTrue(location);
    }

    @Test public void detectsConcurrentChangesBeforeWriting() throws Exception {
        int plan = policy.plan(SAMSUNG | LOCATION);
        location = false;
        assertThrows(IOException.class, () -> policy.apply(plan));
        assertEquals(0, writes);
    }
}
