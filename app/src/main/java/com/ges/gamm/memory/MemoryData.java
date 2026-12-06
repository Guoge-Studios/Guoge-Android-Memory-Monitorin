package com.ges.gamm.memory;

import com.ges.gamm.access.Access;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MemoryData {
    private static final Pattern FIELD = Pattern.compile("^([A-Za-z_()]+):\\s+(\\d+)\\s+kB\\s*$");
    private static final Pattern PSS_ROW = Pattern.compile(
            "^\\s*([0-9,]+)K:\\s+([^\\s]+)\\s+\\(pid\\s+(\\d+)(?:[,)\\s])");
    private static final Pattern PSI = Pattern.compile("^(some|full)\\s+avg10=(\\d+(?:\\.\\d+)?).*");

    private MemoryData() {}

    public record Process(int pid, int uid, String name, long rssKb, long pssKb, boolean system) {
        Process(int pid, int uid, String name, long rssKb, long pssKb) {
            this(pid, uid, name, rssKb, pssKb, uid % 100000 < 10000);
        }
        public String key() { return pid + ":" + uid + ":" + name; }
        public long value(boolean byPss) { return byPss ? pssKb : rssKb; }
    }

    public record AppUsage(int uid, String name, long pssKb, int measured, int processes) {
        String key() { return uid + ":" + name; }
        boolean complete() { return measured == processes; }
    }

    public record Alert(AppUsage app, long growthKb, boolean heavy) {}

    public record Breakdown(long systemKb, long appsKb, long unknownKb, long excessKb, int measured) {}

    public static Breakdown breakdown(Snapshot snapshot) {
        long system = 0, apps = 0;
        int measured = 0;
        for (Process process : snapshot.processes()) {
            if (process.pssKb() < 0) continue;
            if (process.system()) system += process.pssKb();
            else apps += process.pssKb();
            measured++;
        }
        long used = Math.max(0, snapshot.totalKb() - snapshot.availableKb());
        long difference = used - system - apps;
        return new Breakdown(system, apps, Math.max(0, difference), Math.max(0, -difference), measured);
    }


    private static final class AppSample {
        final int uid;
        final String name;
        long pssKb;
        int measured;
        int processes;

        AppSample(int uid, String name) {
            this.uid = uid;
            this.name = name;
        }

        AppUsage usage() { return new AppUsage(uid, name, pssKb, measured, processes); }
    }

    public record Snapshot(long timestamp, Access.Mode mode, long totalKb, long availableKb,
                           long thresholdKb, boolean low, Map<String, Long> fields,
                           double pressureSome, double pressureFull, long zramOriginalKb,
                           long zramStoredKb, long zramRamKb, List<Process> processes,
                           List<Alert> alerts, String status) {
        public float usedRatio() {
            return totalKb <= 0 ? 0f : Math.max(0f, Math.min(1f, 1f - (float) availableKb / totalKb));
        }

        public long field(String key) { return fields.getOrDefault(key, -1L); }
    }

    record Pss(String name, long kb) {}

    public static Map<String, Long> fields(String source) {
        Map<String, Long> result = new LinkedHashMap<>();
        for (String line : source.split("\n")) {
            Matcher matcher = FIELD.matcher(line.trim());
            if (matcher.matches()) {
                try {
                    result.put(matcher.group(1), Long.parseLong(matcher.group(2)));
                } catch (NumberFormatException ignored) {
                    // Ignore values outside the supported numeric range.
                }
            }
        }
        return result;
    }

    static Map<Integer, Pss> pss(String source) {
        Map<Integer, Pss> result = new HashMap<>();
        boolean inSection = false;
        for (String line : source.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.equals("Total PSS by process:")) {
                inSection = true;
                continue;
            }
            if (!inSection) continue;
            if (trimmed.startsWith("Total ") && trimmed.endsWith(":")) break;
            Matcher matcher = PSS_ROW.matcher(line);
            if (matcher.find()) {
                try {
                    int pid = Integer.parseInt(matcher.group(3));
                    long value = Long.parseLong(matcher.group(1).replace(",", ""));
                    result.put(pid, new Pss(matcher.group(2), value));
                } catch (NumberFormatException ignored) {
                    // Ignore malformed vendor output for this row.
                }
            }
        }
        return result;
    }

    static List<Process> processes(String source, Map<Integer, Pss> pss) {
        List<Process> result = new ArrayList<>();
        for (String line : source.split("\n")) {
            String[] parts = line.trim().split("\\s+", 4);
            if (parts.length != 4) continue;
            try {
                int pid = Integer.parseInt(parts[0]);
                int uid = Integer.parseInt(parts[1]);
                if (pid <= 0 || uid < 0) continue;
                long rss = parts[2].matches("\\d+") ? Long.parseLong(parts[2]) : -1;
                Pss measured = pss.get(pid);
                // Ignore PSS from a PID reused between dumpsys and ps.
                long pssKb = measured != null && measured.name().equals(parts[3]) ? measured.kb() : -1;
                result.add(new Process(pid, uid, parts[3], rss, pssKb));
            } catch (NumberFormatException ignored) {
                // Header or a row from an unsupported ps format.
            }
        }
        return Collections.unmodifiableList(result);
    }

    static double pressure(String source, String category) {
        for (String line : source.split("\n")) {
            Matcher matcher = PSI.matcher(line.trim());
            if (matcher.matches() && matcher.group(1).equals(category)) {
                return Double.parseDouble(matcher.group(2));
            }
        }
        return -1;
    }

    static long[] zram(String source) {
        for (String line : source.split("\n")) {
            String[] columns = line.trim().split("\\s+");
            if (columns.length < 3) continue;
            try {
                long original = Long.parseLong(columns[0]);
                long stored = Long.parseLong(columns[1]);
                long ram = Long.parseLong(columns[2]);
                if (original >= 0 && stored >= 0 && ram >= 0) {
                    return new long[] {original / 1024, stored / 1024, ram / 1024};
                }
            } catch (NumberFormatException ignored) {
                // The driver can be absent or access can be denied.
            }
        }
        return new long[] {-1, -1, -1};
    }

    public static List<AppUsage> appUsage(List<Process> processes) {
        Map<String, AppSample> totals = new HashMap<>();
        for (Process process : processes) {
            if (process.system()) continue;
            String name = process.name().split(":", 2)[0];
            String key = process.uid() + ":" + name;
            AppSample sample = totals.computeIfAbsent(key, ignored -> new AppSample(process.uid(), name));
            sample.processes++;
            if (process.pssKb() >= 0) {
                sample.pssKb += process.pssKb();
                sample.measured++;
            }
        }
        List<AppUsage> result = new ArrayList<>();
        for (AppSample sample : totals.values()) {
            if (sample.measured > 0) result.add(sample.usage());
        }
        result.sort((a, b) -> Long.compare(b.pssKb(), a.pssKb()));
        return Collections.unmodifiableList(result);
    }

    static List<Alert> alerts(Snapshot previous, List<Process> current, long totalKb) {
        Map<String, Long> baseline = new HashMap<>();
        if (previous != null) {
            for (AppUsage app : appUsage(previous.processes())) {
                if (app.complete()) baseline.put(app.key(), app.pssKb());
            }
        }
        long heavyThreshold = Math.max(384L * 1024, totalKb / 10);
        List<Alert> alerts = new ArrayList<>();
        for (AppUsage app : appUsage(current)) {
            Long last = baseline.get(app.key());
            long growth = last == null ? 0 : app.pssKb() - last;
            boolean fast = app.complete() && last != null && growth >= Math.max(64L * 1024, last / 2);
            boolean heavy = app.pssKb() >= heavyThreshold;
            if (fast || heavy) alerts.add(new Alert(app, fast ? growth : 0, heavy));
        }
        return Collections.unmodifiableList(alerts);
    }
}
