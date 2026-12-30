package com.limelight.scan;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.widget.Toast;

import androidx.preference.PreferenceManager;

import com.limelight.BuildConfig;
import com.limelight.R;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;

/** Serializes all privileged work, including a disconnect that races a slow bind. */
public final class ScanSession {
    public static final String SAMSUNG = "stream_pause_mcf";
    public static final String LOCATION = "stream_pause_location";
    private static final String JOURNAL = "scan_recovery";
    private static final String PENDING = "pending";
    private static final String TAG = "ArtemisScan";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final IBinder TOKEN = new Binder();
    private static ScanSession active; // worker thread only
    private static Link link;
    private volatile boolean closed;

    public static boolean authorized() {
        try {
            return Process.myUid() < 100000 && Shizuku.pingBinder() && !Shizuku.isPreV11()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public static int options(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return (prefs.getBoolean(SAMSUNG, false) ? ScanPolicy.SAMSUNG : 0)
                | (prefs.getBoolean(LOCATION, false) ? ScanPolicy.LOCATION : 0);
    }

    private static SharedPreferences journal(Context app) {
        return app.getSharedPreferences(JOURNAL, Context.MODE_PRIVATE);
    }

    public static boolean needsRecovery(Context app) {
        return journal(app).getInt(PENDING, 0) != 0;
    }

    public static void initialize(Context app) {
        Shizuku.addBinderReceivedListenerSticky(() -> {
            if (needsRecovery(app) && authorized()) recover(app);
        });
        if (needsRecovery(app)) {
            MAIN.postDelayed(() -> {
                if (needsRecovery(app) && !authorized()) notice(app, R.string.scan_restore_pending);
            }, 5000);
        }
    }

    public void start(Context context) {
        Context app = context.getApplicationContext();
        int options = options(app);
        if (options == 0 || closed) return;
        WORK.execute(() -> {
            if (closed || active == this) return;
            if (active != null || !authorized()) {
                notice(app, R.string.scan_unavailable);
                return;
            }
            try {
                if (!restore(app)) return;
                IScanService service = service(app);
                if (closed) return;
                int plan = service.plan(options);
                if (plan == 0) {
                    notice(app, R.string.scan_unchanged);
                    return;
                }
                // Persist before the first write, including across a Shizuku stop or reboot.
                if (!journal(app).edit().putInt(PENDING, plan).commit()) {
                    throw new IOException("Could not save recovery state");
                }
                service.begin(TOKEN, plan);
                active = this;
                Log.i(TAG, "Applied scan controls: " + plan);
                notice(app, (plan & ScanPolicy.LOCATION) != 0 ?
                        ((plan & ScanPolicy.SAMSUNG) != 0 ? R.string.scan_both_active : R.string.scan_location_active)
                        : R.string.scan_samsung_active);
            } catch (Exception failure) {
                Log.w(TAG, "Stream will continue without scan controls", failure);
                if (restore(app)) notice(app, R.string.scan_unavailable);
            } finally {
                if (active == null) release();
            }
        });
    }

    public void stop(Context context) {
        closed = true;
        Context app = context.getApplicationContext();
        WORK.execute(() -> {
            if (active != this) return;
            active = null;
            restore(app);
            release();
        });
    }

    public static void recover(Context context) {
        Context app = context.getApplicationContext();
        WORK.execute(() -> {
            if (active != null) {
                notice(app, R.string.scan_in_use);
                return;
            }
            if (restore(app)) notice(app, R.string.scan_restored);
            release();
        });
    }

    private static boolean restore(Context app) {
        SharedPreferences prefs = journal(app);
        int saved = prefs.getInt(PENDING, 0);
        if (saved == 0) return true;
        try {
            int remaining = service(app).restore(TOKEN, saved);
            if (prefs.edit().putInt(PENDING, remaining).commit() && remaining == 0) {
                Log.i(TAG, "Restored scan controls");
                return true;
            }
        } catch (Exception failure) {
            Log.w(TAG, "Recovery deferred", failure);
        }
        notice(app, R.string.scan_restore_pending);
        return false;
    }

    private static void notice(Context app, int message) {
        MAIN.post(() -> Toast.makeText(app, message, Toast.LENGTH_LONG).show());
    }

    private static IScanService service(Context app) throws Exception {
        if (link != null && link.remote != null && link.remote.asBinder().pingBinder()) return link.remote;
        if (!authorized()) throw new IOException("Shizuku unavailable");
        link = new Link(app);
        Shizuku.bindUserService(link.args, link);
        if (!link.ready.await(10, TimeUnit.SECONDS) || link.remote == null) {
            throw new IOException("Shizuku service did not start");
        }
        return link.remote;
    }

    private static void release() {
        if (link == null) return;
        try {
            Shizuku.unbindUserService(link.args, link, true);
        } catch (RuntimeException e) {
            Log.w(TAG, "Shizuku disconnected", e);
        } finally {
            link = null;
        }
    }

    private static final class Link implements ServiceConnection {
        final CountDownLatch ready = new CountDownLatch(1);
        final Shizuku.UserServiceArgs args;
        volatile IScanService remote;

        Link(Context app) {
            args = new Shizuku.UserServiceArgs(new ComponentName(app, ScanService.class))
                    .daemon(true).processNameSuffix("scan").version(BuildConfig.VERSION_CODE);
        }

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            remote = IScanService.Stub.asInterface(binder);
            ready.countDown();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            remote = null;
            ready.countDown();
        }
    }
}
