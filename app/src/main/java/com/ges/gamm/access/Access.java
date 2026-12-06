package com.ges.gamm.access;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import rikka.shizuku.Shizuku;

public final class Access implements AutoCloseable {
    public enum Mode {
        LOCAL("本机预览"), ADB("ADB · Shizuku"), ROOT("Root");
        public final String label;
        Mode(String label) { this.label = label; }
    }

    private static final int REQUEST_CODE = 2401;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Shizuku.UserServiceArgs serviceArgs;
    private final Runnable observer;
    private volatile IMonitorService service;
    private volatile Mode mode = Mode.LOCAL;
    private boolean binding;
    private boolean closed;
    private boolean adbRequested;
    private String notice = "";

    private final Runnable bindTimeout = () -> {
        if (service != null || !binding || closed) return;
        detachAdb();
        report("Shizuku 连接超时，请检查服务状态后重试");
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (closed || !adbRequested) return;
            main.removeCallbacks(bindTimeout);
            service = IMonitorService.Stub.asInterface(binder);
            mode = Mode.ADB;
            report("");
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            onBinderDead();
        }

        @Override public void onBindingDied(ComponentName name) {
            onBinderDead();
        }

        @Override public void onNullBinding(ComponentName name) {
            onBinderDead();
        }
    };

    private final Shizuku.OnBinderDeadListener binderDead = this::onBinderDead;
    private final Shizuku.OnRequestPermissionResultListener permissionResult = this::onPermissionResult;

    public Access(Context context, Runnable observer) {
        this.observer = observer;
        serviceArgs = new Shizuku.UserServiceArgs(new ComponentName(context, MonitorService.class))
                .processNameSuffix("gamm_monitor").daemon(false).version(1);
        Shizuku.addBinderDeadListener(binderDead);
        Shizuku.addRequestPermissionResultListener(permissionResult);
    }

    public Mode mode() { return mode; }
    public String notice() { return notice; }

    public void chooseAdb() {
        if (binding || closed) return;
        adbRequested = true;
        try {
            if (!Shizuku.pingBinder()) {
                report("请先在 Shizuku 中通过无线调试启动服务");
                return;
            }
            if (Shizuku.isPreV11() || Shizuku.getVersion() < 13) {
                report("此功能需要 Shizuku 13 或更高版本");
                return;
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bind();
            } else if (Shizuku.shouldShowRequestPermissionRationale()) {
                report("请在 Shizuku 的应用管理中授权 GAMM");
            } else {
                Shizuku.requestPermission(REQUEST_CODE);
            }
        } catch (RuntimeException e) {
            report("Shizuku 服务暂不可用");
        }
    }

    private void onPermissionResult(int requestCode, int grantResult) {
        if (closed || !adbRequested || requestCode != REQUEST_CODE) return;
        if (grantResult == PackageManager.PERMISSION_GRANTED) bind();
        else report("Shizuku 授权未通过");
    }

    private void bind() {
        if (binding) return;
        binding = true;
        try {
            Shizuku.bindUserService(serviceArgs, connection);
            main.postDelayed(bindTimeout, 8000);
            report("正在连接 Shizuku");
        } catch (RuntimeException e) {
            binding = false;
            report("连接 Shizuku 失败");
        }
    }

    private void onBinderDead() {
        if (closed || !adbRequested) return;
        main.removeCallbacks(bindTimeout);
        binding = false;
        service = null;
        if (mode == Mode.ADB) mode = Mode.LOCAL;
        report("Shizuku 连接已断开");
    }

    public boolean probeRoot() {
        CommandRunner.Result result = CommandRunner.run("su", "id -u", 25, false);
        return result.ok() && result.output().trim().equals("0");
    }

    public void useRoot(boolean granted) {
        if (closed) return;
        if (!granted) {
            report("未获得 Root，请在 Root 管理器中检查授权");
            return;
        }
        detachAdb();
        mode = Mode.ROOT;
        report("");
    }

    public void useLocal() {
        if (closed) return;
        detachAdb();
        mode = Mode.LOCAL;
        report("");
    }

    private void report(String message) {
        notice = message;
        observer.run();
    }

    private void detachAdb() {
        adbRequested = false;
        main.removeCallbacks(bindTimeout);
        if (binding) {
            try {
                Shizuku.unbindUserService(serviceArgs, connection, true);
            } catch (RuntimeException ignored) {
                // A stopped Shizuku server has already released its service.
            }
        }
        binding = false;
        service = null;
    }

    public CommandRunner.Result read(Mode source, int operation, int pid) {
        if (source != mode) return unavailable();
        if (source == Mode.ROOT) {
            return runRoot(Commands.read(operation, pid), operation == Commands.PSS
                    || operation == Commands.PROCESSES);
        }
        IMonitorService connected = service;
        if (source != Mode.ADB || connected == null) return unavailable();
        try {
            return CommandRunner.Result.fromBundle(connected.read(operation, pid));
        } catch (RemoteException | RuntimeException e) {
            return new CommandRunner.Result(-1, "Shizuku 读取失败", true);
        }
    }

    public CommandRunner.Result root(String command) {
        if (mode != Mode.ROOT) return unavailable();
        return runRoot(command, false);
    }

    private CommandRunner.Result runRoot(String command, boolean headOnly) {
        return CommandRunner.run("su", "[ \"$(id -u)\" = 0 ] || exit 126; " + command,
                12, headOnly);
    }

    private static CommandRunner.Result unavailable() {
        return new CommandRunner.Result(-1, "授权连接不可用", false);
    }

    @Override public void close() {
        closed = true;
        detachAdb();
        Shizuku.removeBinderDeadListener(binderDead);
        Shizuku.removeRequestPermissionResultListener(permissionResult);
    }
}
