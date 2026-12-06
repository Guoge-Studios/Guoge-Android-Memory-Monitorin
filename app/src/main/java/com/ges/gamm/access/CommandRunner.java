package com.ges.gamm.access;

import android.os.Bundle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class CommandRunner {
    private static final int OUTPUT_LIMIT = 128 * 1024;

    private CommandRunner() {}

    public record Result(int code, String output, boolean uncertain) {
        public boolean ok() { return code == 0 && !uncertain; }

        Bundle toBundle() {
            Bundle bundle = new Bundle();
            bundle.putInt("code", code);
            bundle.putString("output", output);
            bundle.putBoolean("uncertain", uncertain);
            return bundle;
        }

        static Result fromBundle(Bundle bundle) {
            if (bundle == null) return new Result(-1, "服务未返回结果", true);
            return new Result(bundle.getInt("code", -1), bundle.getString("output", ""),
                    bundle.getBoolean("uncertain", true));
        }
    }

    static Result run(String executable, String command, int timeout, boolean headOnly) {
        Process process;
        try {
            process = new ProcessBuilder(executable, "-c", command).redirectErrorStream(true).start();
        } catch (IOException | SecurityException e) {
            return new Result(-1, e.toString(), false);
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        AtomicBoolean truncated = new AtomicBoolean();
        AtomicReference<IOException> readError = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try (InputStream stream = process.getInputStream()) {
                byte[] buffer = new byte[4096];
                for (int count; (count = stream.read(buffer)) != -1; ) {
                    int keep = Math.min(count, OUTPUT_LIMIT - output.size());
                    output.write(buffer, 0, keep);
                    if (keep < count) truncated.set(true);
                }
            } catch (IOException e) {
                readError.set(e);
            }
        }, "gamm-command-output");
        reader.setDaemon(true);
        reader.start();
        try {
            if (!process.waitFor(timeout, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return new Result(-1, "命令超时", true);
            }
            reader.join(1000);
            if (reader.isAlive() || readError.get() != null) {
                return new Result(-1, "命令输出读取不完整", true);
            }
            if (truncated.get() && !headOnly) {
                return new Result(-1, "命令输出超出读取上限", true);
            }
            String body = new String(output.toByteArray(), StandardCharsets.UTF_8);
            if (truncated.get()) {
                int lastLine = body.lastIndexOf('\n');
                body = lastLine < 0 ? "" : body.substring(0, lastLine);
            }
            return new Result(process.exitValue(), body, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, "命令已中断", true);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
