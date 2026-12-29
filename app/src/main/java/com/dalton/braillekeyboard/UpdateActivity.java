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

import java.util.List;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Checks for a newer version of the app, tells what changed and installs it.
 */
public class UpdateActivity extends Activity implements Updater.Listener {
    private static final int PERCENT_STEP = 10;

    private Updater updater;
    private TextView status;
    private Button install;
    private Button later;
    private LinearLayout notes;
    // The version whose notes are shown.
    private String notesVersion;
    private Intent openedConfirmation;

    /**
     * Opens this screen if a newer version was found that the user hasn't been
     * told about.
     */
    static void openOnce(Activity activity) {
        Updater updater = Updater.get(activity);
        if (updater.getState() == Updater.State.AVAILABLE
                && !updater.getVersion().equals(
                        Options.getStringPreference(activity,
                                R.string.pref_update_shown_key, ""))) {
            activity.startActivity(new Intent(activity, UpdateActivity.class));
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.update_title);
        setContentView(R.layout.activity_update);
        status = (TextView) findViewById(R.id.txt_update_status);
        install = (Button) findViewById(R.id.btn_update_install);
        later = (Button) findViewById(R.id.btn_update_later);
        notes = (LinearLayout) findViewById(R.id.update_notes);
        updater = Updater.get(this);
        if (savedInstanceState == null
                && updater.getState() != Updater.State.AVAILABLE) {
            updater.check();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updater.addListener(this);
        onUpdaterChanged();
    }

    @Override
    protected void onPause() {
        updater.removeListener(this);
        super.onPause();
    }

    // Triggered when the user clicks the button to update, or to try again.
    public void onInstall(View view) {
        if (updater.getConfirmation() != null) {
            openConfirmation();
        } else if (updater.getVersion() != null) {
            updater.install();
        } else {
            updater.check();
        }
    }

    // Triggered when the user clicks the button to update another time.
    public void onLater(View view) {
        finish();
    }

    @Override
    public void onUpdaterChanged() {
        Updater.State state = updater.getState();
        if (state == Updater.State.AVAILABLE) {
            Options.writeStringPreference(this, R.string.pref_update_shown_key,
                    updater.getVersion());
        }
        showStatus(describe(state));
        showButtons(state);
        showNotes();
        // Don't let the phone sleep and cut off the download.
        status.setKeepScreenOn(state == Updater.State.DOWNLOADING);
        if (updater.getConfirmation() != null
                && updater.getConfirmation() != openedConfirmation) {
            openConfirmation();
        }
    }

    private void openConfirmation() {
        openedConfirmation = updater.getConfirmation();
        startActivity(openedConfirmation);
    }

    private String describe(Updater.State state) {
        if (!Updater.isSupported()) {
            return getString(R.string.update_development_build);
        }
        switch (state) {
        case UP_TO_DATE:
            return getString(R.string.update_up_to_date,
                    BuildConfig.VERSION_NAME);
        case AVAILABLE:
            return getString(R.string.update_available, updater.getVersion(),
                    BuildConfig.VERSION_NAME);
        case DOWNLOADING:
            // In steps, as the screen reader speaks each change.
            return getString(R.string.update_downloading, updater.getPercent()
                    / PERCENT_STEP * PERCENT_STEP);
        case INSTALLING:
            return getString(R.string.update_installing);
        case FAILED:
            return getString(updater.getError());
        default:
            return getString(R.string.update_checking);
        }
    }

    private void showStatus(String text) {
        // Setting the same text again would make the screen reader repeat it.
        if (!text.contentEquals(status.getText())) {
            status.setText(text);
        }
    }

    private void showButtons(Updater.State state) {
        boolean available = state == Updater.State.AVAILABLE;
        boolean failed = state == Updater.State.FAILED;
        boolean confirming = state == Updater.State.INSTALLING
                && updater.getConfirmation() != null;
        install.setText(available ? R.string.update_install
                : failed ? R.string.update_try_again
                        : R.string.update_continue);
        install.setVisibility(available || failed || confirming ? View.VISIBLE
                : View.GONE);
        later.setVisibility(updater.getVersion() != null
                && (available || failed) ? View.VISIBLE : View.GONE);
    }

    private void showNotes() {
        String version = updater.getVersion();
        if (version == null ? notesVersion == null : version
                .equals(notesVersion)) {
            return;
        }
        notesVersion = version;
        notes.removeAllViews();
        List<Releases.Notes> changes = updater.getNotes();
        if (version == null || changes.isEmpty()) {
            return;
        }
        for (Releases.Notes change : changes) {
            addHeading(getString(R.string.update_whats_new, change.version),
                    android.R.style.TextAppearance_Large);
            for (Releases.Line line : change.lines) {
                switch (line.type) {
                case HEADING:
                    addHeading(line.text,
                            android.R.style.TextAppearance_Medium);
                    break;
                case BULLET:
                    // The screen reader needn't say "bullet" each time.
                    addText("\u2022 " + line.text,
                            android.R.style.TextAppearance_Small)
                            .setContentDescription(line.text);
                    break;
                default:
                    addText(line.text, android.R.style.TextAppearance_Small);
                    break;
                }
            }
        }
    }

    private void addHeading(String text, int appearance) {
        TextView view = addText(text, appearance);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            view.setAccessibilityHeading(true);
        }
    }

    // setTextAppearance(int) needs Android 6.
    @SuppressWarnings("deprecation")
    private TextView addText(String text, int appearance) {
        TextView view = new TextView(this);
        view.setTextAppearance(this, appearance);
        view.setText(text);
        view.setFocusable(true);
        int padding = getResources().getDimensionPixelSize(
                R.dimen.activity_vertical_margin) / 2;
        view.setPadding(0, padding, 0, padding);
        notes.addView(view);
        return view;
    }
}
