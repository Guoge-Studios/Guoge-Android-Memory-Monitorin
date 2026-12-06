package com.ges.gamm.memory;

import com.ges.gamm.access.Access;
import com.ges.gamm.memory.MemoryData.Breakdown;
import com.ges.gamm.memory.MemoryData.Process;
import com.ges.gamm.memory.MemoryData.Snapshot;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ProcessSnapshotTest {
    @Test public void breakdownUsesOnlyPssAndKeepsUnmeasuredRamInUnknown() {
        Snapshot sample = snapshot(200, 80, List.of(
                new Process(10, 10123, "system.package", 70, 30, true),
                new Process(11, 10124, "user.package", 95, 50),
                new Process(12, 10125, "unmeasured", 85, -1)));
        assertEquals(new Breakdown(30, 50, 40, 0, 2), MemoryData.breakdown(sample));
    }

    @Test public void breakdownReportsAReverseDiscrepancyWithoutNegativeSegments() {
        Snapshot sample = snapshot(200, 180, List.of(new Process(11, 10124, "user.package", 95, 50)));
        assertEquals(new Breakdown(0, 50, 0, 30, 1), MemoryData.breakdown(sample));
    }

    @Test public void csvIncludesAllRowsWithEscapingAndBlankUnmeasuredFields() throws Exception {
        Snapshot sample = snapshot(200, 80, List.of(
                new Process(1, 1000, "system", 70, -1),
                new Process(2, 10124, "=user,\"worker\"", -1, 50)));
        StringWriter writer = new StringWriter();
        ProcessCsv.write(sample, writer);
        String csv = writer.toString();
        assertTrue(csv.contains("100,ADB,1,1000,system,\"system\",,70\r\n"));
        assertTrue(csv.contains("100,ADB,2,10124,user,\"'=user,\"\"worker\"\"\",50,\r\n"));
        assertEquals(3, csv.lines().count());
    }

    private static Snapshot snapshot(long total, long available, List<Process> processes) {
        return new Snapshot(100, Access.Mode.ADB, total, available, 0, false,
                Map.of(), -1, -1, -1, -1, -1, processes, List.of(), "");
    }
}
