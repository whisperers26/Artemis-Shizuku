package com.limelight.scan;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;

import com.limelight.R;

import rikka.shizuku.Shizuku;

/** Permission requests only originate from a user tap, never while a stream is starting. */
public final class ScanPreferences implements DefaultLifecycleObserver {
    private static final int REQUEST = 4207;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Context app;
    private final Preference access;
    private final Preference test;
    private final Preference restore;
    private final Shizuku.OnBinderReceivedListener connected = this::refresh;
    private final Shizuku.OnBinderDeadListener disconnected = this::refresh;
    private final Shizuku.OnRequestPermissionResultListener result = this::onResult;
    private ScanSession preview;

    public ScanPreferences(PreferenceFragmentCompat fragment) {
        PreferenceScreen screen = fragment.getPreferenceScreen();
        app = fragment.requireContext().getApplicationContext();
        access = screen.findPreference("scan_access");
        test = screen.findPreference("scan_test");
        restore = screen.findPreference("scan_restore");
        access.setOnPreferenceClickListener(pref -> {
            try {
                if (!Shizuku.pingBinder() || ScanSession.authorized() || Shizuku.shouldShowRequestPermissionRationale()) {
                    Intent manager = app.getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                    fragment.startActivity(manager != null ? manager :
                            new Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")));
                } else {
                    Shizuku.requestPermission(REQUEST);
                }
            } catch (RuntimeException failure) {
                Toast.makeText(app, R.string.scan_unavailable, Toast.LENGTH_LONG).show();
            }
            return true;
        });
        restore.setOnPreferenceClickListener(pref -> {
            ScanSession.recover(app);
            return true;
        });
        test.setOnPreferenceClickListener(pref -> {
            if (preview != null) {
                finishPreview();
            } else if (ScanSession.options(app) == 0) {
                Toast.makeText(app, R.string.scan_choose, Toast.LENGTH_LONG).show();
            } else {
                preview = new ScanSession();
                preview.start(app);
                handler.postDelayed(this::finishPreview, 15000);
            }
            refresh();
            return true;
        });
        fragment.getLifecycle().addObserver(this);
        refresh();
    }

    private void onResult(int code, int resultCode) {
        if (code != REQUEST) return;
        refresh();
        if (ScanSession.authorized() && ScanSession.needsRecovery(app)) ScanSession.recover(app);
    }

    private void refresh() {
        boolean granted = ScanSession.authorized();
        access.setSummary(granted ? R.string.scan_ready :
                (Shizuku.pingBinder() ? R.string.scan_grant : R.string.scan_start));
        test.setEnabled(granted || preview != null);
        test.setTitle(preview == null ? R.string.scan_test : R.string.scan_stop_test);
        restore.setEnabled(granted && preview == null);
    }

    private void finishPreview() {
        handler.removeCallbacksAndMessages(null);
        if (preview != null) {
            preview.stop(app);
            preview = null;
        }
        refresh();
    }

    @Override public void onStart(@NonNull LifecycleOwner owner) {
        Shizuku.addBinderReceivedListenerSticky(connected);
        Shizuku.addBinderDeadListener(disconnected);
        Shizuku.addRequestPermissionResultListener(result);
    }

    @Override public void onResume(@NonNull LifecycleOwner owner) {
        refresh();
    }

    @Override public void onStop(@NonNull LifecycleOwner owner) {
        Shizuku.removeBinderReceivedListener(connected);
        Shizuku.removeBinderDeadListener(disconnected);
        Shizuku.removeRequestPermissionResultListener(result);
        finishPreview();
    }
}
