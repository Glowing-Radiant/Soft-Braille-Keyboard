/*
 * Copyright (C) 2026 The Soft Braille Keyboard Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.dalton.braillekeyboard;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * Updates the app from its releases on GitHub. It finds the newest release,
 * downloads its APK and hands it to Android, which asks the user to confirm and
 * only accepts an APK signed with the same key as the installed app.
 *
 * Only the app's own screens use this, never the keyboard. Use it on the main
 * thread.
 */
final class Updater {
    enum State {
        IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, INSTALLING, FAILED
    }

    interface Listener {
        void onUpdaterChanged();
    }

    private static final String TAG = "Updater";
    private static final long CHECK_INTERVAL_MS = 60 * 60 * 1000;
    private static Updater instance;

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<Listener>();
    private State state = State.IDLE;
    // The newer version, once found, and what changed since the installed one.
    private String version;
    private List<Releases.Notes> notes = Collections.emptyList();
    private int percent;
    private int error;
    private Intent confirmation;
    private long lastCheck;

    static Updater get(Context context) {
        if (instance == null) {
            instance = new Updater(context.getApplicationContext());
        }
        return instance;
    }

    private Updater(Context context) {
        this.context = context;
    }

    /**
     * Development builds are another app, signed with another key, so a release
     * can't replace them.
     */
    static boolean isSupported() {
        return !BuildConfig.DEBUG;
    }

    void addListener(Listener listener) {
        listeners.add(listener);
    }

    void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    State getState() {
        return state;
    }

    /** The newer version, or null if none has been found. */
    String getVersion() {
        return version;
    }

    List<Releases.Notes> getNotes() {
        return notes;
    }

    /** How much has been downloaded, from 0 to 100. */
    int getPercent() {
        return percent;
    }

    /** The message to show when the state is FAILED. */
    int getError() {
        return error;
    }

    /** Checks for an update as the app opens, if the user wants that. */
    void checkOnOpen() {
        boolean wanted = Options.getBooleanPreference(context,
                R.string.pref_check_updates_key, Boolean.parseBoolean(context
                        .getString(R.string.pref_check_updates_default)));
        // Moving between the app's screens isn't worth another check.
        boolean recent = lastCheck != 0 && SystemClock.elapsedRealtime()
                - lastCheck < CHECK_INTERVAL_MS;
        if (wanted && !recent) {
            check();
        }
    }

    void check() {
        if (!isSupported() || state == State.CHECKING
                || state == State.DOWNLOADING || state == State.INSTALLING) {
            return;
        }
        lastCheck = SystemClock.elapsedRealtime();
        version = null;
        setState(State.CHECKING);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String installed = BuildConfig.VERSION_NAME;
                    final String latest = Releases.latestVersion();
                    final boolean newer = Releases.isNewer(latest, installed);
                    final List<Releases.Notes> changes = newer ? readNotes(
                            installed, latest) : Collections
                            .<Releases.Notes> emptyList();
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            version = newer ? latest : null;
                            notes = changes;
                            setState(newer ? State.AVAILABLE
                                    : State.UP_TO_DATE);
                        }
                    });
                } catch (IOException e) {
                    Log.w(TAG, "Can't check for updates", e);
                    postFailure(R.string.update_check_failed);
                }
            }
        }).start();
    }

    private static List<Releases.Notes> readNotes(String installed,
            String latest) {
        try {
            return Releases.notesSince(installed, latest);
        } catch (IOException e) {
            // An update without its notes is better than none.
            Log.w(TAG, "Can't read the release notes", e);
            return Collections.emptyList();
        }
    }

    /** Downloads the version found and asks Android to install it. */
    void install() {
        if (version == null || state == State.DOWNLOADING
                || state == State.INSTALLING) {
            return;
        }
        final String downloading = version;
        percent = 0;
        confirmation = null;
        setState(State.DOWNLOADING);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    download(downloading);
                } catch (IOException e) {
                    Log.w(TAG, "Can't download the update", e);
                    postFailure(R.string.update_download_failed);
                } catch (RuntimeException e) {
                    // Android refused to take the APK.
                    Log.w(TAG, "Can't install the update", e);
                    postFailure(R.string.update_install_failed);
                }
            }
        }).start();
    }

    // Writes the APK straight into an install session, so it is stored once.
    private void download(String version) throws IOException {
        PackageInstaller installer = context.getPackageManager()
                .getPackageInstaller();
        for (PackageInstaller.SessionInfo old : installer.getMySessions()) {
            abandon(installer, old.getSessionId());
        }
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        int id = installer.createSession(params);
        boolean committed = false;
        try {
            PackageInstaller.Session session = installer.openSession(id);
            try {
                String checksum = Releases.apkChecksum(version);
                if (!checksum.equals(copyApk(version, session))) {
                    throw new IOException("The download is damaged");
                }
                // Before committing, as the answer can come at once.
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        setState(State.INSTALLING);
                    }
                });
                session.commit(resultIntent(id).getIntentSender());
                committed = true;
            } finally {
                session.close();
            }
        } finally {
            if (!committed) {
                abandon(installer, id);
            }
        }
    }

    // Returns the SHA-256 of what was copied.
    private String copyApk(String version, PackageInstaller.Session session)
            throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        HttpURLConnection connection = Releases.openApk(version);
        try {
            int size = connection.getContentLength();
            InputStream in = connection.getInputStream();
            OutputStream out = session.openWrite("base.apk", 0, size);
            try {
                byte[] buffer = new byte[65536];
                long done = 0;
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    out.write(buffer, 0, read);
                    digest.update(buffer, 0, read);
                    done += read;
                    if (size > 0) {
                        postPercent((int) (done * 100 / size));
                    }
                }
                session.fsync(out);
            } finally {
                out.close();
            }
        } finally {
            connection.disconnect();
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) {
            hex.append(String.format(Locale.ROOT, "%02x", b));
        }
        return hex.toString();
    }

    private static void abandon(PackageInstaller installer, int id) {
        try {
            installer.abandonSession(id);
        } catch (RuntimeException e) {
            // It has already ended.
        }
    }

    private PendingIntent resultIntent(int id) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android adds the result to the intent.
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        return PendingIntent.getBroadcast(context, id, new Intent(context,
                UpdateReceiver.class), flags);
    }

    /** Called with Android's answers about the installation. */
    void onInstallResult(int status, Intent confirm) {
        switch (status) {
        case PackageInstaller.STATUS_PENDING_USER_ACTION:
            confirmation = confirm;
            setState(State.INSTALLING);
            break;
        case PackageInstaller.STATUS_SUCCESS:
            // Android closes the app to replace it, so this is rarely seen.
            version = null;
            setState(State.UP_TO_DATE);
            break;
        case PackageInstaller.STATUS_FAILURE_ABORTED:
            fail(R.string.update_cancelled);
            break;
        case PackageInstaller.STATUS_FAILURE_STORAGE:
            fail(R.string.update_no_storage);
            break;
        case PackageInstaller.STATUS_FAILURE_CONFLICT:
        case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
            fail(R.string.update_signed_differently);
            break;
        default:
            fail(R.string.update_install_failed);
            break;
        }
    }

    /**
     * Android's screen that asks to confirm the installation, or null. Only a
     * visible activity can open it.
     */
    Intent getConfirmation() {
        return confirmation;
    }

    private void postPercent(final int newPercent) {
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (percent != newPercent) {
                    percent = newPercent;
                    notifyListeners();
                }
            }
        });
    }

    private void postFailure(final int message) {
        handler.post(new Runnable() {
            @Override
            public void run() {
                fail(message);
            }
        });
    }

    private void fail(int message) {
        error = message;
        confirmation = null;
        setState(State.FAILED);
    }

    private void setState(State newState) {
        state = newState;
        notifyListeners();
    }

    private void notifyListeners() {
        // A copy, as a listener may open a screen and stop listening.
        for (Listener listener : new ArrayList<Listener>(listeners)) {
            listener.onUpdaterChanged();
        }
    }
}
