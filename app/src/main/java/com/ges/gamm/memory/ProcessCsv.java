package com.ges.gamm.memory;

import com.ges.gamm.memory.MemoryData.Process;
import com.ges.gamm.memory.MemoryData.Snapshot;
import java.io.IOException;
import java.io.Writer;

public final class ProcessCsv {
    private ProcessCsv() {}

    public static void write(Snapshot snapshot, Writer writer) throws IOException {
        writer.write("sample_time_ms,source,pid,uid,category,name,pss_kib,rss_kib\r\n");
        for (Process process : snapshot.processes()) {
            String name = process.name();
            String trimmed = name.stripLeading();
            if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0) name = "'" + name;
            writer.write(snapshot.timestamp() + "," + snapshot.mode().name() + "," + process.pid()
                    + "," + process.uid() + "," + (process.system() ? "system" : "user")
                    + ",\"" + name.replace("\"", "\"\"") + "\"," + metric(process.pssKb())
                    + "," + metric(process.rssKb()) + "\r\n");
        }
    }

    private static String metric(long kib) {
        return kib < 0 ? "" : Long.toString(kib);
    }
}
