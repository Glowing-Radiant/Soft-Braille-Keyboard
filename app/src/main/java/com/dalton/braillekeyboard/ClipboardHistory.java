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

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.PersistableBundle;
import android.preference.PreferenceManager;
import android.util.Log;

/**
 * Remembers the text copied while this keyboard is the default keyboard, so
 * it can be pasted again from the clipboard history granularity. Android
 * keeps only the latest clip and lets only the default keyboard and the app
 * in focus read it, so the keyboard keeps its own list.
 *
 * Clips the copying app marks as sensitive, such as passwords from a
 * password manager, are left out. The history is kept in the app's private
 * files, which aren't backed up, and is forgotten when the setting is turned
 * off.
 */
public final class ClipboardHistory {
    private static final String TAG = "ClipboardHistory";
    private static final String FILE = "clipboard_history.json";
    private static final int MAX_ITEMS = 25;
    // ClipDescription.EXTRA_IS_SENSITIVE, added in Android 13.
    private static final String EXTRA_IS_SENSITIVE =
            "android.content.extra.IS_SENSITIVE";

    private static ClipboardHistory instance;

    private final Context context;
    private final ClipboardManager clipboard;
    // Newest first.
    private final List<String> items = new ArrayList<String>();
    private boolean listening;

    private final ClipboardManager.OnPrimaryClipChangedListener clipListener = new ClipboardManager.OnPrimaryClipChangedListener() {

        @Override
        public void onPrimaryClipChanged() {
            addCurrentClip();
        }
    };

    // Kept in a field, as preferences only hold weak references to it.
    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener = new SharedPreferences.OnSharedPreferenceChangeListener() {

        @Override
        public void onSharedPreferenceChanged(SharedPreferences prefs,
                String key) {
            if (context.getString(R.string.pref_clipboard_history_key)
                    .equals(key) && !isEnabled()) {
                clear();
            }
        }
    };

    private ClipboardHistory(Context context) {
        this.context = context.getApplicationContext();
        clipboard = (ClipboardManager) this.context
                .getSystemService(Context.CLIPBOARD_SERVICE);
        load();
    }

    /**
     * Returns the clipboard history of the app.
     */
    public static synchronized ClipboardHistory get(Context context) {
        if (instance == null) {
            instance = new ClipboardHistory(context);
        }
        return instance;
    }

    /**
     * Starts recording copied text. Called when the keyboard service starts,
     * as Android only tells the default keyboard about clips of other apps.
     */
    public void start() {
        if (listening) {
            return;
        }
        listening = true;
        clipboard.addPrimaryClipChangedListener(clipListener);
        PreferenceManager.getDefaultSharedPreferences(context)
                .registerOnSharedPreferenceChangeListener(prefListener);
        if (!isEnabled()) {
            clear();
        }
    }

    /**
     * Stops recording copied text.
     */
    public void stop() {
        if (!listening) {
            return;
        }
        listening = false;
        clipboard.removePrimaryClipChangedListener(clipListener);
        PreferenceManager.getDefaultSharedPreferences(context)
                .unregisterOnSharedPreferenceChangeListener(prefListener);
    }

    /**
     * Whether the user wants the clipboard history.
     */
    public boolean isEnabled() {
        String byDefault = context
                .getString(R.string.pref_clipboard_history_default);
        return Options.getBooleanPreference(context,
                R.string.pref_clipboard_history_key,
                Boolean.parseBoolean(byDefault));
    }

    /**
     * Adds the clip now on the clipboard, if it is text that isn't sensitive.
     * Text already in the history moves to the top.
     */
    public void addCurrentClip() {
        if (!isEnabled()) {
            return;
        }
        String text;
        try {
            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0
                    || isSensitive(clip.getDescription())) {
                return;
            }
            CharSequence coerced = clip.getItemAt(0).coerceToText(context);
            text = coerced != null ? coerced.toString() : null;
        } catch (RuntimeException e) {
            // Android refuses when the keyboard isn't allowed to read it.
            Log.w(TAG, "Can't read the clipboard", e);
            return;
        }
        if (text == null || text.trim().length() == 0) {
            return;
        }
        if (!items.isEmpty() && items.get(0).equals(text)) {
            return;
        }
        items.remove(text);
        items.add(0, text);
        while (items.size() > MAX_ITEMS) {
            items.remove(items.size() - 1);
        }
        save();
    }

    private static boolean isSensitive(ClipDescription description) {
        if (description == null
                || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return false;
        }
        PersistableBundle extras = description.getExtras();
        return extras != null && extras.getBoolean(EXTRA_IS_SENSITIVE);
    }

    /**
     * The remembered text, newest first.
     */
    public List<String> getItems() {
        return new ArrayList<String>(items);
    }

    /**
     * Forgets one item of the history.
     */
    public void remove(String text) {
        if (items.remove(text)) {
            save();
        }
    }

    /**
     * Forgets the whole history.
     */
    public void clear() {
        items.clear();
        context.deleteFile(FILE);
    }

    private void load() {
        File file = new File(context.getFilesDir(), FILE);
        if (!file.exists()) {
            return;
        }
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] data = new byte[(int) file.length()];
            int read = 0;
            while (read < data.length) {
                int count = in.read(data, read, data.length - read);
                if (count < 0) {
                    break;
                }
                read += count;
            }
            JSONArray array = new JSONArray(new String(data, 0, read,
                    "UTF-8"));
            for (int i = 0; i < array.length() && i < MAX_ITEMS; i++) {
                items.add(array.getString(i));
            }
        } catch (IOException e) {
            Log.w(TAG, "Can't read the clipboard history", e);
        } catch (JSONException e) {
            Log.w(TAG, "Can't read the clipboard history", e);
        } finally {
            close(in);
        }
    }

    private void save() {
        OutputStream out = null;
        try {
            out = context.openFileOutput(FILE, Context.MODE_PRIVATE);
            out.write(new JSONArray(items).toString().getBytes("UTF-8"));
        } catch (IOException e) {
            Log.w(TAG, "Can't save the clipboard history", e);
        } finally {
            close(out);
        }
    }

    private static void close(Closeable stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException e) {
                // Nothing more to do.
            }
        }
    }
}
