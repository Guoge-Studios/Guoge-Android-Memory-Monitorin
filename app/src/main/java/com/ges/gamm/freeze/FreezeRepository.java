package com.ges.gamm.freeze;

import android.app.admin.DeviceAdminReceiver;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.net.VpnService;
import android.provider.Settings;
import android.provider.Telephony;
import android.telecom.TelecomManager;
import com.ges.gamm.access.Access;
import com.ges.gamm.access.CommandRunner.Result;
import com.ges.gamm.access.Commands;
import java.io.IOException;
import java.io.Writer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class FreezeRepository implements AutoCloseable {
    private static final long RECOVERY_DELAY_MS = 15_000;
    private static final int USER = android.os.Process.myUid() / 100000;
    private static final Set<String> PROTECTED = new HashSet<>(Arrays.asList(
            "moe.shizuku.privileged.api", "com.topjohnwu.magisk", "me.weishu.kernelsu", "me.bmax.apatch",
            "android", "com.android.settings", "com.android.systemui", "com.android.shell"));

    public record Candidate(String id, String label) {}
    public record Owned(String id, String label, boolean ready) {}
    public record Event(long time, String batch, String id, String label, String action,
                        String status, int before, int after, String detail) {}
    public record Overview(List<Candidate> candidates, List<Owned> owned, List<Event> events) {}
    public record Batch(int applied, int failed, int pending, String firstIssue) {}
    private record PackageState(ApplicationInfo info, int setting, String identity) {}

    private final Context context;
    private final PackageManager packages;
    private final FreezeJournal journal;
    private final Access access;

    public FreezeRepository(Context context, Access access) {
        this.context = context.getApplicationContext();
        this.access = access;
        packages = context.getPackageManager();
        journal = new FreezeJournal(this.context);
    }

    public Overview overview(boolean loadCandidates) {
        reconcile();
        List<Owned> owned = new ArrayList<>();
        Set<String> tracked = new HashSet<>();
        for (FreezeJournal.Entry entry : journal.active(USER)) {
            owned.add(new Owned(entry.id(), entry.label(), entry.phase().equals(FreezeJournal.FROZEN)));
            tracked.add(entry.id());
        }
        return new Overview(loadCandidates ? candidates(tracked) : Collections.emptyList(), owned, journal.history());
    }

    private List<Candidate> candidates(Set<String> tracked) {
        Set<String> protectedPackages = protectedPackages();
        List<Candidate> result = new ArrayList<>();
        for (ApplicationInfo info : packages.getInstalledApplications(0)) {
            String id = info.packageName;
            if (tracked.contains(id)) continue;
            try {
                if (eligible(info, protectedPackages)
                        && FreezePolicy.canFreeze(packages.getApplicationEnabledSetting(id), info.enabled)) {
                    result.add(new Candidate(id, label(info)));
                }
            } catch (IllegalArgumentException ignored) {
                // App removed while building the list.
            }
        }
        result.sort((a, b) -> a.label().compareToIgnoreCase(b.label()));
        return result;
    }

    private Set<String> protectedPackages() {
        Set<String> ids = new HashSet<>(PROTECTED);
        ids.add(context.getPackageName());
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        for (ResolveInfo resolved : packages.queryIntentActivities(home, 0)) {
            ids.add(resolved.activityInfo.packageName);
        }
        addActivities(ids, new Intent(Intent.ACTION_DIAL));
        try {
            TelecomManager telecom = context.getSystemService(TelecomManager.class);
            if (telecom != null) ids.add(telecom.getDefaultDialerPackage());
        } catch (SecurityException ignored) {
            // Dialer intent handlers are already protected.
        }
        try {
            ids.add(Telephony.Sms.getDefaultSmsPackage(context));
        } catch (SecurityException ignored) {
            // The messaging intent below still protects visible SMS handlers.
        }
        addActivities(ids, new Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:")));
        addActivities(ids, new Intent(Intent.ACTION_ASSIST));
        for (ResolveInfo resolved : packages.queryBroadcastReceivers(
                new Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED), 0)) {
            ids.add(resolved.activityInfo.packageName);
        }
        try {
            DevicePolicyManager policy = context.getSystemService(DevicePolicyManager.class);
            List<ComponentName> admins = policy == null ? null : policy.getActiveAdmins();
            if (admins != null) for (ComponentName admin : admins) ids.add(admin.getPackageName());
        } catch (SecurityException ignored) {
            // Declared device-admin receivers are already protected.
        }
        for (ResolveInfo resolved : packages.queryIntentServices(new Intent(VpnService.SERVICE_INTERFACE), 0)) {
            ids.add(resolved.serviceInfo.packageName);
        }
        for (String action : Arrays.asList("android.view.InputMethod",
                "android.accessibilityservice.AccessibilityService",
                "android.service.notification.NotificationListenerService",
                "android.service.voice.VoiceInteractionService")) {
            for (ResolveInfo resolved : packages.queryIntentServices(new Intent(action), 0)) {
                ids.add(resolved.serviceInfo.packageName);
            }
        }
        for (String setting : Arrays.asList(Settings.Secure.DEFAULT_INPUT_METHOD,
                Settings.Secure.ENABLED_INPUT_METHODS, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                "enabled_notification_listeners", "assistant", "voice_interaction_service")) {
            String value;
            try {
                value = Settings.Secure.getString(context.getContentResolver(), setting);
            } catch (SecurityException ignored) {
                continue;
            }
            if (value == null) continue;
            for (String entry : value.split(":")) {
                ComponentName component = ComponentName.unflattenFromString(entry.split(";", 2)[0]);
                if (component != null) ids.add(component.getPackageName());
            }
        }
        return ids;
    }

    private void addActivities(Set<String> ids, Intent intent) {
        for (ResolveInfo resolved : packages.queryIntentActivities(intent, 0)) {
            ids.add(resolved.activityInfo.packageName);
        }
    }

    private boolean eligible(ApplicationInfo info, Set<String> protectedPackages) {
        if (info.uid % 100000 < 10000 || protectedPackages.contains(info.packageName)
                || (info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                | ApplicationInfo.FLAG_PERSISTENT)) != 0) return false;
        String[] members = packages.getPackagesForUid(info.uid);
        return members != null && members.length == 1 && members[0].equals(info.packageName);
    }

    public Batch change(Collection<String> ids, boolean restore) {
        reconcile();
        String batch = UUID.randomUUID().toString();
        Map<String, FreezeJournal.Entry> active = new HashMap<>();
        for (FreezeJournal.Entry entry : journal.active(USER)) active.put(entry.id(), entry);
        int applied = 0;
        int failed = 0;
        int pending = 0;
        String firstIssue = "";
        for (String id : new LinkedHashSet<>(ids)) {
            FreezeJournal.Entry entry = active.get(id);
            if (entry == null) entry = new FreezeJournal.Entry(id, id, USER, "", -1, "", 0);
            boolean prepared = false;
            try {
                if (access.mode() != Access.Mode.ROOT) throw new IllegalStateException("此操作需要 Root");
                PackageState state = inspect(id);
                if (restore) {
                    if (!entry.phase().equals(FreezeJournal.FROZEN)
                            || !entry.identity().equals(state.identity()) || state.setting() != FreezePolicy.DISABLED) {
                        throw new IllegalStateException("没有可恢复的 GAMM 冻结状态");
                    }
                } else {
                    if (active.containsKey(id)
                            || !eligible(state.info(), protectedPackages())
                            || !FreezePolicy.canFreeze(state.setting(), state.info().enabled)) {
                        throw new IllegalStateException("应用当前状态不允许冻结");
                    }
                    entry = new FreezeJournal.Entry(id, label(state.info()), USER, state.identity(),
                            state.setting(), "", 0);
                }
                int from = restore ? FreezePolicy.DISABLED : entry.original();
                int to = restore ? entry.original() : FreezePolicy.DISABLED;
                String command = Commands.changePackage(USER, id, to);
                entry = journal.prepare(batch, entry, restore);
                prepared = true;
                PackageState checked = inspect(id);
                if (!checked.identity().equals(entry.identity()) || checked.setting() != from) {
                    journal.finish(entry, FreezeJournal.CONFLICT, false, "写入前应用状态发生变化");
                    failed++;
                    if (firstIssue.isEmpty()) firstIssue = "应用状态已变化";
                    continue;
                }

                Result result = access.root(command);
                PackageState observed = inspect(id);
                if (!observed.identity().equals(entry.identity())) {
                    journal.finish(entry, FreezeJournal.CONFLICT, false, "操作期间安装身份已变化");
                    failed++;
                    if (firstIssue.isEmpty()) firstIssue = "安装身份已变化";
                    continue;
                }
                FreezePolicy.Outcome outcome = FreezePolicy.evaluate(from, to, observed.setting());
                if (outcome == FreezePolicy.Outcome.APPLIED) {
                    journal.finish(entry, FreezeJournal.APPLIED, !restore, "已核对系统状态");
                    applied++;
                } else if (outcome == FreezePolicy.Outcome.UNCHANGED && result.uncertain()) {
                    pending++;
                    if (firstIssue.isEmpty()) firstIssue = result.output();
                } else {
                    boolean unchanged = outcome == FreezePolicy.Outcome.UNCHANGED;
                    String detail = unchanged ? summarize(result.output(), "系统状态未变") : "检测到外部状态变化";
                    journal.finish(entry, unchanged ? FreezeJournal.FAILED : FreezeJournal.CONFLICT,
                            unchanged && restore, detail);
                    failed++;
                    if (firstIssue.isEmpty()) firstIssue = detail;
                }
            } catch (PackageManager.NameNotFoundException | RuntimeException e) {
                String detail = summarize(e.getMessage(), "无法核对应用");
                if (prepared) pending++;
                else {
                    journal.reject(batch, entry, restore, detail);
                    failed++;
                }
                if (firstIssue.isEmpty()) firstIssue = detail;
            }
        }
        return new Batch(applied, failed, pending, firstIssue);
    }

    private void reconcile() {
        long now = System.currentTimeMillis();
        for (FreezeJournal.Entry entry : journal.active(USER)) {
            boolean frozen = entry.phase().equals(FreezeJournal.FROZEN);
            if (!frozen && now - journal.startedAt(entry.event()) < RECOVERY_DELAY_MS) continue;
            PackageState observed;
            try {
                observed = inspect(entry.id());
            } catch (PackageManager.NameNotFoundException missing) {
                closeConflict(entry, frozen, "应用已卸载");
                continue;
            } catch (RuntimeException unavailable) {
                continue;
            }
            if (!entry.identity().equals(observed.identity())) {
                closeConflict(entry, frozen, "应用安装身份已变化");
                continue;
            }
            if (frozen) {
                if (observed.setting() != FreezePolicy.DISABLED) {
                    closeConflict(entry, true, "应用状态已在 GAMM 外部更改");
                }
                continue;
            }
            boolean restore = entry.phase().equals(FreezeJournal.RESTORING);
            int from = restore ? FreezePolicy.DISABLED : entry.original();
            int to = restore ? entry.original() : FreezePolicy.DISABLED;
            switch (FreezePolicy.evaluate(from, to, observed.setting())) {
                case APPLIED -> journal.finish(entry, FreezeJournal.APPLIED, !restore, "已核对中断后的系统状态");
                case UNCHANGED -> journal.finish(entry, FreezeJournal.INTERRUPTED, restore, "前次操作中断，原状态仍有效");
                case CONFLICT -> closeConflict(entry, false, "中断后检测到其他系统状态");
            }
        }
    }

    private void closeConflict(FreezeJournal.Entry entry, boolean frozen, String detail) {
        if (frozen) journal.externalChange(entry, detail);
        else journal.finish(entry, FreezeJournal.CONFLICT, false, detail);
    }

    private PackageState inspect(String id) throws PackageManager.NameNotFoundException {
        PackageInfo info = packages.getPackageInfo(id, PackageManager.GET_SIGNING_CERTIFICATES);
        if (info.applicationInfo == null || info.signingInfo == null) {
            throw new IllegalStateException("无法验证应用安装身份");
        }
        Signature[] signatures = info.signingInfo.hasMultipleSigners()
                ? info.signingInfo.getApkContentsSigners() : info.signingInfo.getSigningCertificateHistory();
        if (signatures == null || signatures.length == 0) throw new IllegalStateException("缺少签名");
        List<String> fingerprints = new ArrayList<>();
        if (info.signingInfo.hasMultipleSigners()) {
            for (Signature signer : signatures) fingerprints.add(fingerprint(signer));
            Collections.sort(fingerprints);
        } else fingerprints.add(fingerprint(signatures[0]));
        String identity = info.firstInstallTime + ":" + info.applicationInfo.uid
                + ":" + String.join(",", fingerprints);
        return new PackageState(info.applicationInfo, packages.getApplicationEnabledSetting(id), identity);
    }

    private static String fingerprint(Signature signer) {
        try {
            byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray());
            StringBuilder result = new StringBuilder(fingerprint.length * 2);
            for (byte value : fingerprint) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private String label(ApplicationInfo info) {
        return info.loadLabel(packages).toString();
    }

    private static String summarize(String detail, String fallback) {
        if (detail == null || detail.trim().isEmpty()) return fallback;
        return detail.trim().substring(0, Math.min(detail.trim().length(), 200));
    }

    public void export(Writer writer) throws IOException { journal.export(writer); }

    @Override public void close() { journal.close(); }
}
