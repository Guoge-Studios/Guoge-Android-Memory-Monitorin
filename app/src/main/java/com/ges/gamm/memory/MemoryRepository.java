package com.ges.gamm.memory;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import com.ges.gamm.access.Access;
import com.ges.gamm.access.CommandRunner.Result;
import com.ges.gamm.access.Commands;
import com.ges.gamm.memory.MemoryData.Process;
import com.ges.gamm.memory.MemoryData.Snapshot;
import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.Collections;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;

public final class MemoryRepository {
    private final ActivityManager manager;
    private final Access access;
    private final PackageManager packages;

    public MemoryRepository(Context context, Access access) {
        manager = context.getSystemService(ActivityManager.class);
        this.access = access;
        packages = context.getPackageManager();
    }

    public Snapshot sample(Access.Mode mode, Snapshot previous, boolean includeProcesses) {
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(info);
        Map<String, Long> fields = MemoryData.fields(readMemInfo());
        double some = -1;
        double full = -1;
        long[] zram = {-1, -1, -1};
        boolean sameMode = previous != null && previous.mode() == mode;
        List<Process> processes = sameMode ? previous.processes() : Collections.emptyList();
        List<MemoryData.Alert> alerts = sameMode ? previous.alerts() : Collections.emptyList();
        String status = sameMode ? previous.status() : "";
        if (mode != Access.Mode.LOCAL) {
            Result system = access.read(mode, Commands.MEMORY, 0);
            if (system.ok()) {
                String[] sections = system.output().split("GAMM_(?:PSI|ZRAM)\\n", -1);
                Map<String, Long> privilegedFields = MemoryData.fields(sections[0]);
                if (!privilegedFields.isEmpty()) fields = privilegedFields;
                if (sections.length > 1) {
                    some = MemoryData.pressure(sections[1], "some");
                    full = MemoryData.pressure(sections[1], "full");
                }
                if (sections.length > 2) zram = MemoryData.zram(sections[2]);
            }
            if (includeProcesses) {
                Result pss = access.read(mode, Commands.PSS, 0);
                Result ps = access.read(mode, Commands.PROCESSES, 0);
                Map<Integer, MemoryData.Pss> totals = pss.ok()
                        ? MemoryData.pss(pss.output()) : Collections.emptyMap();
                processes = ps.ok() ? classify(MemoryData.processes(ps.output(), totals)) : Collections.emptyList();
                Snapshot baseline = sameMode && System.currentTimeMillis() - previous.timestamp() <= 45_000
                        ? previous : null;
                alerts = MemoryData.alerts(baseline, processes, info.totalMem / 1024);
                if (processes.isEmpty()) status = "进程数据不可用，请检查授权或设备限制";
                else if (totals.isEmpty() || processes.stream().noneMatch(p -> p.pssKb() >= 0)) {
                    status = "PSS 暂不可用，以下 RSS 包含共享页";
                } else {
                    status = "";
                }
            }
        }
        return new Snapshot(System.currentTimeMillis(), mode, info.totalMem / 1024, info.availMem / 1024,
                info.threshold / 1024, info.lowMemory, Collections.unmodifiableMap(fields), some, full,
                zram[0], zram[1], zram[2], processes, alerts, status);
    }

    private List<Process> classify(List<Process> processes) {
        Set<Integer> systemAppIds = new HashSet<>();
        for (ApplicationInfo app : packages.getInstalledApplications(0)) {
            if ((app.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) {
                systemAppIds.add(app.uid % 100000);
            }
        }
        List<Process> classified = new ArrayList<>(processes.size());
        for (Process process : processes) {
            boolean system = process.system() || systemAppIds.contains(process.uid() % 100000);
            classified.add(new Process(process.pid(), process.uid(), process.name(),
                    process.rssKb(), process.pssKb(), system));
        }
        return Collections.unmodifiableList(classified);
    }

    public String detail(Access.Mode mode, Process process) {
        if (mode == Access.Mode.LOCAL || mode != access.mode()) return "进程详情需要重新授权。";
        Result before = access.read(mode, Commands.PROCESSES, 0);
        if (!sameProcess(before, process)) return "进程已退出、被替换或不可读取。";
        Result detail = access.read(mode, Commands.DETAIL, process.pid());
        StringBuilder text = new StringBuilder();
        if (detail.ok() && !detail.output().trim().isEmpty()) text.append(detail.output().trim());
        if (mode == Access.Mode.ROOT) {
            Result proc = access.root(Commands.rootDetail(process.pid()));
            if (proc.ok() && !proc.output().trim().isEmpty()) {
                if (text.length() > 0) text.append("\n\n");
                text.append(proc.output().trim()
                        .replace("GAMM_ROLLUP", "smaps_rollup").replace("GAMM_OOM", "oom_score_adj"));
            }
        }
        if (!sameProcess(access.read(mode, Commands.PROCESSES, 0), process)) {
            return "读取期间进程已退出、被替换或不可读取。";
        }
        return text.length() == 0 ? "设备未返回可读取的进程详情。" : text.toString();
    }

    private boolean sameProcess(Result result, Process expected) {
        return result.ok() && MemoryData.processes(result.output(), Collections.emptyMap())
                .stream().anyMatch(candidate -> candidate.key().equals(expected.key()));
    }

    private String readMemInfo() {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/meminfo"))) {
            StringBuilder output = new StringBuilder();
            for (String line; (line = reader.readLine()) != null; ) output.append(line).append('\n');
            return output.toString();
        } catch (IOException | SecurityException e) {
            return "";
        }
    }
}
