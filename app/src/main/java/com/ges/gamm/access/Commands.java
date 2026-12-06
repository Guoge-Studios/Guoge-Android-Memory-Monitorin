package com.ges.gamm.access;

import java.util.Objects;
import java.util.regex.Pattern;

public final class Commands {
    public static final int MEMORY = 1;
    public static final int PROCESSES = 2;
    public static final int PSS = 3;
    public static final int DETAIL = 4;
    private static final Pattern PACKAGE = Pattern.compile("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+");

    private Commands() {}

    static String read(int operation, int pid) {
        return switch (operation) {
            case MEMORY -> "cat /proc/meminfo; echo GAMM_PSI; cat /proc/pressure/memory; "
                    + "echo GAMM_ZRAM; cat /sys/block/zram0/mm_stat; true";
            case PROCESSES -> "ps -A -o PID,UID,RSS,NAME";
            case PSS -> "dumpsys -t 7 meminfo";
            case DETAIL -> {
                if (pid <= 0) throw new IllegalArgumentException("Invalid PID");
                yield "dumpsys -t 5 meminfo " + pid;
            }
            default -> throw new IllegalArgumentException("Unknown read operation");
        };
    }

    public static String rootDetail(int pid) {
        if (pid <= 0) throw new IllegalArgumentException("Invalid PID");
        return "cat /proc/" + pid + "/status; echo GAMM_ROLLUP; cat /proc/" + pid
                + "/smaps_rollup; echo GAMM_OOM; cat /proc/" + pid + "/oom_score_adj; true";
    }

    public static String changePackage(int user, String name, int state) {
        if (user < 0 || !PACKAGE.matcher(Objects.requireNonNull(name)).matches()) {
            throw new IllegalArgumentException("Invalid package target");
        }
        String action = switch (state) {
            case 0 -> "default-state";
            case 1 -> "enable";
            case 3 -> "disable-user";
            default -> throw new IllegalArgumentException("Invalid package state");
        };
        return "pm " + action + " --user " + user + " " + name;
    }
}
