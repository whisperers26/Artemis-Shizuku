package com.limelight.scan;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The only two device settings this fork can change. No commands come from IPC. */
final class ScanPolicy {
    static final int SAMSUNG = 1;
    static final int LOCATION = 2;
    static final int EXPLICIT_ENABLE = 4;
    static final String PACKAGE = "com.samsung.android.mcfds";
    private static final Pattern USER_STATE =
            Pattern.compile("(?m)^\\s*User 0: [^\\n]*?\\benabled=(\\d+)\\b");

    interface Commands {
        String run(String... args) throws IOException;
    }

    private final Commands cmd;

    ScanPolicy(Commands cmd) {
        this.cmd = cmd;
    }

    private int state() throws IOException {
        Matcher match = USER_STATE.matcher(cmd.run("dumpsys", "package", PACKAGE));
        if (!match.find()) return -1;
        return Integer.parseInt(match.group(1));
    }

    private boolean location() throws IOException {
        String value = cmd.run("cmd", "location", "is-location-enabled", "--user", "0");
        if (!value.equals("true") && !value.equals("false")) throw new IOException("Location unavailable");
        return Boolean.parseBoolean(value);
    }

    // Only record settings that actually need changing. Respect already-disabled services.
    int plan(int requested) throws IOException {
        int changes = 0;
        if ((requested & SAMSUNG) != 0) {
            int current = state();
            if ((current == 0 || current == 1) &&
                    cmd.run("pm", "list", "packages", "-e", "--user", "0", PACKAGE)
                            .equals("package:" + PACKAGE)) {
                changes |= SAMSUNG;
                if (current == 1) changes |= EXPLICIT_ENABLE;
            }
        }
        if ((requested & LOCATION) != 0 && location()) changes |= LOCATION;
        return changes;
    }

    void apply(int changes) throws IOException {
        if (plan(changes) != changes) throw new IOException("Device state changed before start");
        if ((changes & SAMSUNG) != 0) {
            cmd.run("pm", "disable-user", "--user", "0", PACKAGE);
            if (state() != 3) throw new IOException("Samsung package did not stop");
        }
        if ((changes & LOCATION) != 0) {
            cmd.run("cmd", "location", "set-location-enabled", "false", "--user", "0");
            if (location()) throw new IOException("Location stayed on");
        }
    }

    /** Return just the changes that still need recovery, even if one operation failed. */
    int restore(int changes) {
        int remaining = changes;
        if ((changes & LOCATION) != 0) {
            try {
                if (!location()) cmd.run("cmd", "location", "set-location-enabled", "true", "--user", "0");
                if (location()) remaining &= ~LOCATION;
            } catch (IOException ignored) { /* keep for retry */ }
        }
        if ((changes & SAMSUNG) != 0) {
            try {
                int current = state();
                if (current == 3) {
                    boolean explicit = (changes & EXPLICIT_ENABLE) != 0;
                    cmd.run("pm", explicit ? "enable" : "default-state", "--user", "0", PACKAGE);
                    current = state();
                }
                if (current != -1 && current != 3) remaining &= ~(SAMSUNG | EXPLICIT_ENABLE);
            } catch (IOException ignored) { /* keep for retry */ }
        }
        return remaining;
    }
}
