package com.limelight.scan;

import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import androidx.annotation.Keep;

import com.limelight.BuildConfig;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Runs in a separate Shizuku user service so a client crash can still be rolled back. */
@Keep
public final class ScanService extends IScanService.Stub implements IBinder.DeathRecipient {
    private final ScanPolicy policy = new ScanPolicy(ScanService::run);
    private IBinder owner;
    private int pending;
    private int clientUid = -1;

    public ScanService() {}

    private static String run(String... args) throws IOException {
        Process process = new ProcessBuilder(args).redirectErrorStream(true).start();
        FutureTask<String> result = new FutureTask<>(() -> {
            try (InputStream input = process.getInputStream()) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] bytes = new byte[8192];
                int count;
                while ((count = input.read(bytes)) != -1) buffer.write(bytes, 0, count);
                if (process.waitFor() != 0) throw new IOException("Command failed");
                return buffer.toString("UTF-8").trim();
            }
        });
        new Thread(result, "ScanCommand").start();
        try {
            return result.get(6, TimeUnit.SECONDS);
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IOException("Device command failed", failure);
        } finally {
            process.destroy();
        }
    }

    private void checkClient() {
        int caller = Binder.getCallingUid();
        if (clientUid == caller) return;
        try {
            String app = BuildConfig.APPLICATION_ID;
            String packages = run("pm", "list", "packages", "-U", "--user", "0", app);
            for (String entry : packages.split("\n")) {
                if (entry.equals("package:" + app + " uid:" + caller)) {
                    clientUid = caller;
                    return;
                }
            }
        } catch (IOException e) {
            throw new SecurityException("Cannot verify client", e);
        }
        throw new SecurityException("Scan controls require the device owner's Artemis app");
    }

    @Override public synchronized int plan(int requested) {
        checkClient();
        if (owner != null || pending != 0) throw new IllegalStateException("Recovery required");
        try {
            return policy.plan(requested);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot inspect initial settings", e);
        }
    }

    @Override public synchronized void begin(IBinder token, int changes) throws RemoteException {
        checkClient();
        if (owner != null || pending != 0) throw new IllegalStateException("Session in progress");
        token.linkToDeath(this, 0);
        owner = token;
        pending = changes;
        try {
            policy.apply(changes);
        } catch (IOException | RuntimeException failure) {
            rollback();
            throw new IllegalStateException("Cannot apply scan controls", failure);
        }
    }

    @Override public synchronized int restore(IBinder token, int journal) {
        checkClient();
        if (owner != null && owner != token && owner.isBinderAlive()) {
            throw new IllegalStateException("Another client owns the stream");
        }
        if (pending == 0) pending = journal;
        return rollback();
    }

    private int rollback() {
        if (owner != null) {
            owner.unlinkToDeath(this, 0);
            owner = null;
        }
        pending = policy.restore(pending);
        if (pending != 0) Log.w("ArtemisScan", "Device settings need recovery");
        return pending;
    }

    @Override public synchronized void binderDied() {
        if (owner != null && !owner.isBinderAlive()) rollback();
    }

    @Override public synchronized void destroy() {
        rollback();
        System.exit(0);
    }
}
