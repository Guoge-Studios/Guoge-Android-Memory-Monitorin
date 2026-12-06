package com.ges.gamm.memory;

import com.ges.gamm.access.Access;
import com.ges.gamm.memory.MemoryData.Process;
import com.ges.gamm.memory.MemoryData.Snapshot;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class MemoryDataTest {
    @Test public void correlatesOnlyMatchingNamesAndIdsAndStopsAtNextPssSection() {
        String dump = """
                Total PSS by process:
                   831,221K: com.example.one (pid 101 / activities)
                    81,501K: system_server (pid 408)
                    70,504K: old.process (pid 57)
                Total PSS by OOM adjustment:
                    12,400K: not.a.real.match (pid 209)
                """;
        String ps = """
                PID UID RSS NAME
                101 10100 950100 com.example.one
                408 1000 123000 system_server
                57 10080 - replacement.process
                209 10044 45004 not.a.real.match
                """;
        List<Process> processes = MemoryData.processes(ps, MemoryData.pss(dump));
        assertEquals(4, processes.size());
        assertEquals(831221, processes.get(0).pssKb());
        assertEquals(81501, processes.get(1).pssKb());
        assertTrue(processes.get(1).system());
        assertEquals(-1, processes.get(2).pssKb());
        assertEquals(-1, processes.get(2).rssKb());
        assertEquals(-1, processes.get(3).pssKb());
    }

    @Test public void missingKernelMetricsStayUnknown() {
        assertEquals(Long.valueOf(719), MemoryData.fields("Cached: 719 kB\nHugePages_Total: 0\n").get("Cached"));
        assertEquals(0.25, MemoryData.pressure("some avg10=0.25 avg60=2.00 total=12\n", "some"), 0.0001);
        assertEquals(-1, MemoryData.pressure("Permission denied\n", "full"), 0.0001);
        assertArrayEquals(new long[] {30, 12, 16}, MemoryData.zram("30720 12288 16384 0 0"));
        assertArrayEquals(new long[] {-1, -1, -1}, MemoryData.zram("No such file"));
    }

    @Test public void aggregatesApplicationSubprocessesAndIgnoresIncompleteGrowth() {
        List<Process> old = List.of(
                new Process(12, 10100, "com.example", 200000, 90000),
                new Process(16, 10100, "com.example:worker", 180000, -1));
        Snapshot baseline = new Snapshot(100, Access.Mode.ADB, 8000000, 4000000,
                100000, false, Map.of(), -1, -1, -1, -1, -1, old, List.of(), "");
        List<Process> current = List.of(
                new Process(12, 10100, "com.example", 300000, 180000),
                new Process(16, 10100, "com.example:worker", 180000, 90000));
        MemoryData.AppUsage app = MemoryData.appUsage(current).get(0);
        assertEquals(270000, app.pssKb());
        assertEquals(2, app.measured());
        assertTrue(MemoryData.alerts(baseline, current, 8000000).isEmpty());
    }

    @Test public void anomaliesCompareOnlyMatchingApplicationUids() {
        Process old = new Process(12, 10100, "com.example", 200000, 100000);
        Snapshot baseline = new Snapshot(100, Access.Mode.ADB, 8000000, 4000000,
                100000, false, Map.of(), -1, -1, -1, -1, -1, List.of(old), List.of(), "");
        List<MemoryData.Alert> alerts = MemoryData.alerts(baseline, List.of(
                new Process(12, 10100, "com.example", 300000, 180000),
                new Process(12, 10101, "com.example", 300000, 180000),
                new Process(13, 1000, "system_server", 990000, 910000),
                new Process(16, 110100, "com.large", 990000, 810000)), 8000000);
        assertEquals(2, alerts.size());
        assertTrue(alerts.get(0).heavy());
        assertEquals(80000, alerts.get(1).growthKb());
    }
}
