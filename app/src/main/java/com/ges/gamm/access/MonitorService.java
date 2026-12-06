package com.ges.gamm.access;

import android.os.Bundle;

// Shizuku constructs this binder in its privileged user-service process.
public final class MonitorService extends IMonitorService.Stub {
    public MonitorService() {}

    @Override public Bundle read(int operation, int pid) {
        return CommandRunner.run("/system/bin/sh", Commands.read(operation, pid), 10,
                operation == Commands.PSS || operation == Commands.PROCESSES).toBundle();
    }

    @Override public void destroy() {
        System.exit(0);
    }
}
