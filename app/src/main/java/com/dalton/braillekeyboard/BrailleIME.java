/*
 * Copyright (C) 2016 The Soft Braille Keyboard Authors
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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import android.Manifest;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.os.Build;
import android.os.Process;
import android.inputmethodservice.InputMethodService;
import android.inputmethodservice.Keyboard;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import com.googlecode.eyesfree.braille.translate.TableInfo;

/**
 * Implementation of an Input method service for Android.
 * 
 * Specifically, this IME service implements the capabilities to support Braille
 * input from a BrailleView and several editing capabilities.
 * 
 * You should not instantiate this class directly rather it will create it's own
 * View with the onCreateView method and set this service in that View to
 * facilitate communication between the View and the IME. You should communicate
 * according to the KeyboardListener interface and consult that for further
 * documentation.
 * 
 */
public class BrailleIME extends InputMethodService implements KeyboardListener {
    private static final long EDITOR_ACTION_DELAY_MS = 50;

    private final List<Byte> cells = new ArrayList<Byte>();
    private final StringBuilder composingText = new StringBuilder();
    // With a contracted table the cells of a word are held back until the
    // word ends, since each new cell can change what the earlier ones mean.
    private boolean holdingCells = false;

    private BrailleParser brailleParser;
    private BrailleView brailleView = null;
    private int caps;
    private int cursor = -1;
    private int mark = -1;
    private boolean predictionOn;
    private boolean selectAll = false;
    private boolean inputViewStarted = false;
    // The keyboard menu is on screen, so touches go to the screen reader.
    private boolean menuShown = false;
    private AlertDialog switchKeyboardDialog;
    // The user chose to keep this keyboard while no screen reader is on.
    private boolean switchKeyboardDeclined = false;
    private final int[] keyboardLocation = new int[2];
    private final Rect keyboardBounds = new Rect();

    // Keeps the TalkBack touch passthrough region in sync with the keyboard's
    // position on screen.
    private final ViewTreeObserver.OnGlobalLayoutListener layoutListener = new ViewTreeObserver.OnGlobalLayoutListener() {

        @Override
        public void onGlobalLayout() {
            updateTouchPassthrough();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        // Only the default keyboard hears of text copied in other apps.
        ClipboardHistory.get(this).start();
        if (brailleParser == null) {
            brailleParser = new BrailleParser(this,
                    new BrailleParser.BrailleParserListener() {

                        @Override
                        public void onTranslatorReady(int status) {
                            brailleParserReady(status);
                        }
                    });
        }
    }

    @Override
    public View onCreateInputView() {
        super.onCreateInputView();
        if (brailleView != null) {
            brailleView.getViewTreeObserver().removeOnGlobalLayoutListener(
                    layoutListener);
        }
        brailleView = (BrailleView) getLayoutInflater().inflate(
                R.layout.keyboard, null);
        brailleView.getViewTreeObserver().addOnGlobalLayoutListener(
                layoutListener);

        if (!Options.getBooleanPreference(this,
                R.string.pref_has_asked_record_audio_key, false)) {
            Options.switchBooleanPreference(this,
                    R.string.pref_has_asked_record_audio_key, false);
            // Android 6+ show a permission dialog for record audio dangerous
            // permission.
            // Only do this once on the very first run though.
            if (checkPermission(Manifest.permission.RECORD_AUDIO,
                    Process.myPid(), Process.myUid()) != PackageManager.PERMISSION_GRANTED) {
                Intent intent = new Intent(this, IntentActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                intent.setAction(getString(R.string.action_record_audio_permission));
                startActivity(intent);
            }
        }
        return brailleView;
    }

    @Override
    public void onStartInput(EditorInfo info, boolean restarting) {
        super.onStartInput(info, restarting);
        // remove any existing selection.
        selectAll = false;
        mark = -1;

        predictionOn = false;
        // We are now going to initialize our state based on the type of
        // text being edited.
        switch (info.inputType & InputType.TYPE_MASK_CLASS) {
        case InputType.TYPE_CLASS_TEXT:
            predictionOn = true;
            // We now look for a few special variations of text that will
            // modify our behavior.
            int variation = info.inputType & InputType.TYPE_MASK_VARIATION;
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_URI) {
                // Do not display predictions / what the user is typing
                // when they are entering a password or uri.
                predictionOn = false;
            }

            if ((info.inputType & InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE) != 0) {
                predictionOn = false;
            }
            break;
        default:
        }
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        if (!restarting && brailleView != null) {
            // Tell the user the keyboard is ready, but only the first time it
            // starts for this input field, not restarts. That'll be annoying.
            brailleView.onInitialiseForInput(this, this);
        }
        brailleParser.setTranslator(this);
        inputViewStarted = true;
        updateTouchPassthrough();
        if (!restarting) {
            maybeOfferOtherKeyboard();
        }
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        super.onFinishInputView(finishingInput);
        inputViewStarted = false;
        TouchPassthroughService.clearKeyboardRegion();
        dismissSwitchKeyboardDialog();
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            finishComposingText(false);
        }

        if (brailleView != null) {
            brailleView.close();
        }
    }

    @Override
    public void onWindowShown() {
        super.onWindowShown();
        updateTouchPassthrough();
    }

    @Override
    public void onWindowHidden() {
        super.onWindowHidden();
        TouchPassthroughService.clearKeyboardRegion();
        dismissSwitchKeyboardDialog();
    }

    /**
     * When the user asked for it in the settings, offers to switch to another
     * keyboard if the keyboard opens while no screen reader is on, for example
     * when someone who can see is using the device.
     */
    private void maybeOfferOtherKeyboard() {
        AccessibilityManager accessibilityManager = (AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
        if (accessibilityManager.isTouchExplorationEnabled()) {
            // Ask again the next time the screen reader is off.
            switchKeyboardDeclined = false;
            return;
        }
        if (switchKeyboardDeclined
                || brailleView == null
                || !Options.getBooleanPreference(this,
                        R.string.pref_offer_switch_keyboard_key, Boolean
                                .parseBoolean(getString(R.string.pref_offer_switch_keyboard_default)))) {
            return;
        }
        // The dialog needs the keyboard's window, which isn't attached yet.
        brailleView.post(new Runnable() {
            @Override
            public void run() {
                showSwitchKeyboardDialog();
            }
        });
    }

    private void showSwitchKeyboardDialog() {
        if (!inputViewStarted || brailleView == null
                || brailleView.getWindowToken() == null
                || (switchKeyboardDialog != null && switchKeyboardDialog
                        .isShowing())) {
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(this,
                android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.switch_keyboard_title)
                .setMessage(R.string.switch_keyboard_message)
                .setPositiveButton(R.string.switch_keyboard_switch,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                switchToPreviousKeyboard();
                            }
                        })
                .setNegativeButton(R.string.switch_keyboard_keep, null)
                .setNeutralButton(R.string.switch_keyboard_never,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                Options.writeBooleanPreference(BrailleIME.this,
                                        R.string.pref_offer_switch_keyboard_key,
                                        false);
                            }
                        }).create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                // Don't ask again while the screen reader stays off.
                switchKeyboardDeclined = true;
            }
        });
        // Attach the dialog to the keyboard's window, as an input method has
        // no activity to show it from.
        Window window = dialog.getWindow();
        WindowManager.LayoutParams params = window.getAttributes();
        params.token = brailleView.getWindowToken();
        params.type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG;
        window.setAttributes(params);
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        switchKeyboardDialog = dialog;
        dialog.show();
    }

    private void dismissSwitchKeyboardDialog() {
        if (switchKeyboardDialog != null) {
            switchKeyboardDialog.dismiss();
            switchKeyboardDialog = null;
        }
    }

    // Goes back to the keyboard used before this one, or lets the user pick
    // one where that isn't supported.
    private void switchToPreviousKeyboard() {
        finishComposingText();
        boolean switched = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switched = switchToPreviousInputMethod();
        }
        if (!switched) {
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .showInputMethodPicker();
        }
    }

    @Override
    public void onDestroy() {
        TouchPassthroughService.clearKeyboardRegion();
        ClipboardHistory.get(this).stop();
        super.onDestroy();
        if (brailleParser != null) {
            brailleParser.destroy();
            brailleParser = null;
        }
    }

    // While the keyboard menu is shown, back goes back in it rather than
    // hiding the keyboard.
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && menuShown) {
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && menuShown) {
            if (!event.isCanceled() && brailleView != null) {
                brailleView.backInMenu();
            }
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        // The view dictates whether we are using the full screen.
        // If the keyboard is being used it will always take up the whole
        // screen.
        // If the keyboard is in the shrink state it will not use the full
        // screen.
        return brailleView != null ? !brailleView.getShrinkKeyboard() : false;
    }

    /**
     * While the expanded keyboard is on screen, ask TouchPassthroughService to
     * route touches on it straight to the keyboard, bypassing screen reader
     * explore by touch. The shrunk keyboard is left to the screen reader so it
     * can be found and activated like any other control, as is the keyboard
     * menu.
     */
    private void updateTouchPassthrough() {
        BrailleView view = brailleView;
        if (view == null || !inputViewStarted || !view.isShown() || menuShown
                || view.getShrinkKeyboard() || view.getWidth() == 0
                || view.getHeight() == 0 || view.getDisplay() == null) {
            TouchPassthroughService.clearKeyboardRegion();
            return;
        }
        view.getLocationOnScreen(keyboardLocation);
        keyboardBounds.set(keyboardLocation[0], keyboardLocation[1],
                keyboardLocation[0] + view.getWidth(), keyboardLocation[1]
                        + view.getHeight());
        TouchPassthroughService.setKeyboardRegion(view.getDisplay()
                .getDisplayId(), keyboardBounds);
    }

    private void brailleParserReady(int status) {
        if (status == BrailleParser.STATUS_OK) {
            if (brailleView != null) {
                brailleView.setLocale(getLocale());
            }
        }
    }

    @Override
    public ExtractedText getAllText() {
        InputConnection ic = getCurrentInputConnection();
        return ic.getExtractedText(new ExtractedTextRequest(), 0);
    }

    @Override
    public CharSequence getTextBeforeCursor(int n) {
        InputConnection ic = getCurrentInputConnection();
        return ic.getTextBeforeCursor(n, 0);
    }

    @Override
    public CharSequence getTextAfterCursor(int n) {
        InputConnection ic = getCurrentInputConnection();
        return ic.getTextAfterCursor(n, 0);
    }

    @Override
    public CharSequence getSelectedText(int flags) {
        InputConnection ic = getCurrentInputConnection();
        return ic.getSelectedText(flags);
    }

    @Override
    public boolean setSelection() {
        int cursor = 0;
        if (!selectAll) {
            cursor = getCursor();
        }

        int[] positions = getSelectionBoundaries(cursor);
        return mark >= 0 && positions != null ? setSelection(positions[0],
                positions[1]) : false;
    }

    @Override
    public boolean setSelection(int cursor) {
        // Disable any selection first.
        if (selectAll) {
            toggleMark();
            selectAll = false;
        }
        finishComposingText();
        this.cursor = cursor;

        // Set the cursor to the new requested position.
        return setSelection(cursor, cursor);
    }

    @Override
    public boolean performContextMenuAction(int id) {
        InputConnection ic = getCurrentInputConnection();
        return ic.performContextMenuAction(id);
    }

    @Override
    public boolean deleteSurroundingText(int before, int after) {
        InputConnection ic = getCurrentInputConnection();
        selectAll = false;
        return ic.deleteSurroundingText(before, after);
    }

    @Override
    public boolean deleteSelection() {
        InputConnection ic = getCurrentInputConnection();
        int cursor = 0;
        if (!selectAll) {
            cursor = getCursor();
        }
        int[] positions = getSelectionBoundaries(cursor);
        setSelection(positions[1], positions[1]);
        return ic.deleteSurroundingText(positions[1] - positions[0], 0);
    }

    @Override
    public boolean toggleMark() {
        int cursor = getCursor();
        if (cursor == mark || selectAll) {
            mark = -1;
            selectAll = false;
        } else {
            mark = cursor;
        }
        return mark != -1 ? true : false;
    }

    @Override
    public int getCursor() {
        ExtractedText extractedText = getAllText();
        if (extractedText != null) {
            if (extractedText.startOffset + extractedText.selectionStart == extractedText.startOffset
                    + extractedText.selectionEnd) {
                cursor = extractedText.startOffset
                        + extractedText.selectionStart;
            }
        } else {
            cursor = -1;
        }
        return cursor;
    }

    @Override
    public boolean deselect() {
        if (!selectAll) {
            int cursor = getCursor();
            return setSelection(cursor, cursor);
        } else { // todo fix this eg. moving the cursor should remove select all
            return false;
        }
    }

    @Override
    public boolean setCursorToStartOfSelection() {
        cursor = Math.min(getCursor(), mark);
        return setSelection(cursor, cursor);
    }

    @Override
    public boolean selectAll() {
        getCursor();
        ExtractedText text = getAllText();
        if (text != null) {
            mark = text.text.length();
            setSelection(0, mark + 1);
            selectAll = true;
        }
        return selectAll;
    }

    @Override
    public boolean isSelectAll() {
        return selectAll;
    }

    @Override
    public Locale getLocale() {
        if (brailleParser != null) {
            TableInfo table = brailleParser.getTable(this);
            return table != null ? table.getLocale() : null;
        }
        return null;
    }

    @Override
    public int getDots() {
        if (brailleParser != null) {
            return brailleParser.getBrailleType(this).dots;
        }
        return -1;
    }

    @Override
    public String handleTypedCharacter(byte dots) {
        if (brailleParser != null) {
            if (cells.isEmpty()) {
                holdingCells = brailleParser.isContracted();
            }
            if (holdingCells) {
                return holdCharacter(dots);
            }
            String oldText = composingText.toString();
            setCells(dots);
            String text = brailleParser.backTranslate(this,
                    cells.toArray(new Byte[cells.size()]));
            if (text != null) {
                text = compose(text.subSequence(0, text.length()));
            } else { // unable to translate this byte string
                cells.remove(cells.size() - 1);
                return null;
            }

            // Return the update to the input field to be read to the user.
            return text != null ? stringDifference(oldText, text) : null;
        }
        return null;
    }

    @Override
    public String backTranslate(Byte[] cells, boolean uncontracted) {
        if (brailleParser == null) {
            return null;
        }
        return uncontracted ? brailleParser.backTranslateUncontracted(cells)
                : brailleParser.backTranslate(this, cells);
    }

    // Holds a cell of a contracted word and returns what it adds to the word.
    private String holdCharacter(byte dots) {
        setCells(dots);
        Byte[] typed = cells.toArray(new Byte[cells.size()]);
        String text = brailleParser.backTranslate(this, typed);
        if (text == null) {
            cells.remove(cells.size() - 1);
            return null;
        }
        return describeLastCell(typed);
    }

    // Says what the last of the held cells adds to the word. Letters are
    // said as the uncontracted table reads them, so the user hears letters
    // rather than contractions that change as the word goes on. Cells that
    // table has no letters for, such as "ch" or "in", or that end a
    // contraction it can't read, such as "time", are said as the
    // contraction they are in the word.
    private String describeLastCell(Byte[] word) {
        Byte[] before = new Byte[word.length - 1];
        System.arraycopy(word, 0, before, 0, before.length);
        String contracted = change(brailleParser.backTranslate(this, before),
                brailleParser.backTranslate(this, word));
        String uncontracted = change(
                brailleParser.backTranslateUncontracted(before),
                brailleParser.backTranslateUncontracted(word));
        // A cell after one the uncontracted table can't read finishes a
        // contraction, like dot 5 then t for "time".
        boolean afterContraction = before.length > 1
                && !brailleParser.uncontractedReads(before[before.length - 1]);
        return chooseCellEcho(afterContraction ? "" : uncontracted,
                contracted);
    }

    /**
     * Chooses how to say a typed cell of a contracted word: its uncontracted
     * reading if that is letters, else its contracted reading if that has
     * letters, else whichever isn't empty.
     */
    static String chooseCellEcho(String uncontracted, String contracted) {
        if (isLetters(uncontracted)) {
            return uncontracted;
        }
        if (hasLetter(contracted)) {
            return contracted;
        }
        return uncontracted.length() > 0 ? uncontracted : contracted;
    }

    // The text added to a word, or "" if nothing was. Null translations
    // count as no text.
    private static String change(String before, String after) {
        before = before == null ? "" : before;
        after = after == null ? "" : after;
        if (before.equalsIgnoreCase(after)) {
            return "";
        }
        return stringDifference(before, after);
    }

    private static boolean isLetters(String text) {
        if (text.length() == 0) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isLetter(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasLetter(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetter(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String deleteHeldCell() {
        if (!holdingCells || cells.size() <= 1 || brailleParser == null) {
            return null;
        }
        String deleted = describeLastCell(cells.toArray(new Byte[cells
                .size()]));
        cells.remove(cells.size() - 1);
        return deleted;
    }

    // Writes the word made of the held cells to the editor.
    private void commitHeldCells(InputConnection ic) {
        String text = brailleParser == null ? null : brailleParser
                .backTranslate(this, cells.toArray(new Byte[cells.size()]));
        if (text == null || text.length() == 0) {
            return;
        }
        if (selectAll) {
            toggleMark();
            selectAll = false;
        }
        updateShiftState();
        text = capitalise(text).toString();
        if (predictionOn) {
            ic.commitText(text, 1);
        } else {
            // One character at a time, as compose() does.
            for (int i = 0; i < text.length(); i++) {
                ic.commitText(text.subSequence(i, i + 1), 1);
            }
        }
    }

    @Override
    public int switchBrailleType() {
        finishComposingText();
        if (brailleParser != null) {
            return brailleParser.switchBrailleType(this).dots;
        }
        return -1;
    }

    @Override
    public String switchTable() {
        finishComposingText();
        if (brailleParser != null) {
            return brailleParser.switchTable(this);
        }
        return null;
    }

    @Override
    public List<String> getTableNames() {
        List<String> names = new ArrayList<String>();
        if (brailleParser != null) {
            for (TableInfo table : brailleParser.getSwitchTables(this)) {
                names.add(BrailleParser.describeTable(this, table));
            }
        }
        return names;
    }

    @Override
    public int getTableIndex() {
        if (brailleParser == null) {
            return -1;
        }
        TableInfo active = brailleParser.getTable(this);
        List<TableInfo> tables = brailleParser.getSwitchTables(this);
        for (int i = 0; active != null && i < tables.size(); i++) {
            if (tables.get(i).getId().equals(active.getId())) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public String selectTable(int index) {
        finishComposingText();
        if (brailleParser == null) {
            return null;
        }
        List<TableInfo> tables = brailleParser.getSwitchTables(this);
        if (index < 0 || index >= tables.size()) {
            return null;
        }
        return brailleParser.selectTable(this, tables.get(index));
    }

    @Override
    public void onMenuShown(boolean shown) {
        menuShown = shown;
        updateTouchPassthrough();
    }

    @Override
    public boolean isPasswordField() {
        int inputType = getCurrentInputEditorInfo().inputType;
        return (inputType & InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0;
    }

    private String compose(CharSequence text) {
        if (composingText.length() == 0) {
            updateShiftState(); // auto-caps
        }

        InputConnection ic = getCurrentInputConnection();
        if (selectAll) {
            toggleMark();
            selectAll = false;
        }

        // Braille is context specific and the text previously can change as the
        // user adds more Braille patterns.
        // First make sure the new text gets capitalised in the appropriate way
        // according to auto-capitalisation rules.
        text = capitalise(text);

        if (predictionOn) {
            // we can use composing text capabilities of android to make life
            // easy and efficient here.
            composingText.setLength(0);
            composingText.append(text);
            ic.setComposingText(composingText.toString(),
                    composingText.length());
        } else if (text.length() > 0) {
            // We have something to write to the field.
            // The IME could do strange things with our input here.
            // First clear our last text translation from n-1 Braille cells.
            ic.deleteSurroundingText(composingText.length(), 0);
            composingText.setLength(0);
            composingText.append(text);

            // Now write the text corresponding to n Braille cells.
            // We must write individual characters so that the input field
            // doesn't misbehave.
            // This is the case for some fields that do validation like banking
            // apps for security and auto-completing fields.
            for (int i = 0; i < text.length(); i++) {
                ic.commitText(text.subSequence(i, i + 1), 1);
            }
        }

        // return the new text we wrote if any.
        return text.toString();
    }

    // Capitalise the text if auto-caps is enabled and the IME told us to
    // capitalise this first character.
    private CharSequence capitalise(CharSequence text) {
        if (Options
                .getBooleanPreference(
                        this,
                        R.string.pref_auto_caps_key,
                        Boolean.parseBoolean(getString(R.string.pref_auto_caps_default)))) {
            if (caps != 0 && text != null) {
                if (text.length() > 0) {
                    text = String
                            .valueOf(Character.toUpperCase(text.charAt(0)))
                            + text.subSequence(1, text.length());
                }
            }
        }
        return text;
    }

    @Override
    public void onKey(int keyCode) {
        InputConnection ic = getCurrentInputConnection();
        // disable selection
        if (selectAll) {
            toggleMark();
            selectAll = false;
        }
        finishComposingText();
        switch (keyCode) {
        case Keyboard.KEYCODE_DELETE:
            ic.deleteSurroundingText(1, 0);
            break;
        case Keyboard.KEYCODE_DONE:
        case '\n':
            keyDownUp(ic, KeyEvent.KEYCODE_ENTER);
            break;
        default:
            if (keyCode >= '0' && keyCode <= '9') {
                keyDownUp(ic, keyCode - '0' + KeyEvent.KEYCODE_0);
            } else {
                ic.commitText(String.valueOf((char) keyCode), 1);
            }
            break;
        }
    }

    /**
     * Helper to send a key down / key up pair to the current editor.
     */
    private void keyDownUp(InputConnection ic, int keyEventCode) {
        ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyEventCode));
        ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyEventCode));
    }

    @Override
    public int[] getSelectionRange() {
        ExtractedText text = getAllText();
        if (text == null) {
            return null;
        }
        return new int[] { text.startOffset + text.selectionStart,
                text.startOffset + text.selectionEnd };
    }

    @Override
    public boolean selectRange(int anchor, int focus) {
        // A real selection replaces the mark based selection.
        selectAll = false;
        mark = -1;
        return setSelection(anchor, focus);
    }

    @Override
    public boolean performEditorAction() {
        final InputConnection ic = getCurrentInputConnection();
        EditorInfo info = getCurrentInputEditorInfo();
        if (ic == null || info == null || brailleView == null) {
            return false;
        }
        final int action = info.imeOptions & EditorInfo.IME_MASK_ACTION;
        // A field that holds many lines and names no action, like many
        // messaging apps' fields, has nothing to submit: its "action" would
        // only add a line or do nothing.
        if (action == EditorInfo.IME_ACTION_NONE
                || (action == EditorInfo.IME_ACTION_UNSPECIFIED
                        && isMultiLine(info))) {
            return false;
        }
        finishComposingText();
        // Some apps, such as Google Messages, check what there is to send
        // asynchronously, so the action follows the text after a moment, as
        // in TalkBack's braille keyboard. It runs even in fields that don't
        // want the enter key to trigger it, like many messaging apps.
        brailleView.postDelayed(new Runnable() {
            @Override
            public void run() {
                ic.performEditorAction(action);
            }
        }, EDITOR_ACTION_DELAY_MS);
        return true;
    }

    @Override
    public boolean insertNewline() {
        InputConnection ic = getCurrentInputConnection();
        EditorInfo info = getCurrentInputEditorInfo();
        if (ic == null || info == null) {
            return false;
        }
        if (selectAll) {
            toggleMark();
            selectAll = false;
        }
        finishComposingText();
        if (info.inputType == InputType.TYPE_NULL) {
            // Editors without text support, such as terminals, only
            // understand keys.
            keyDownUp(ic, KeyEvent.KEYCODE_ENTER);
            return true;
        }
        // The enter key would perform the editor's action in many apps, like
        // sending a message, so commit the line break as text.
        if (!isMultiLine(info)) {
            return false;
        }
        ic.commitText("\n", 1);
        return true;
    }

    private static boolean isMultiLine(EditorInfo info) {
        return (info.inputType & (InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE)) != 0;
    }

    @Override
    public boolean allowsCorrections() {
        EditorInfo info = getCurrentInputEditorInfo();
        if (info == null || (info.inputType & InputType.TYPE_MASK_CLASS)
                != InputType.TYPE_CLASS_TEXT) {
            return false;
        }
        switch (info.inputType & InputType.TYPE_MASK_VARIATION) {
        case InputType.TYPE_TEXT_VARIATION_PASSWORD:
        case InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD:
        case InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD:
        case InputType.TYPE_TEXT_VARIATION_URI:
        case InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS:
        case InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS:
        case InputType.TYPE_TEXT_VARIATION_FILTER:
            return false;
        default:
            return (info.inputType & InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) == 0;
        }
    }

    @Override
    public void hideKeyboard() {
        finishComposingText();
        requestHideSelf(0);
    }

    @Override
    public void switchToNextKeyboard() {
        finishComposingText();
        boolean switched = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switched = switchToNextInputMethod(false);
        }
        if (!switched) {
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .showInputMethodPicker();
        }
    }

    private boolean setSelection(int start, int end) {
        InputConnection ic = getCurrentInputConnection();
        finishComposingText();
        return ic.setSelection(start, end);
    }

    private int[] getSelectionBoundaries(int cursor) {
        int[] array = null;
        ExtractedText text = getAllText();
        if (text != null) {
            mark = mark > text.text.length() ? text.text.length() : mark;
            array = new int[2];
            array[0] = Math.min(cursor, mark);
            array[1] = Math.max(cursor, mark);
            array[1] = array[1] < text.text.length() ? array[1] + 1 : array[1];
        }
        return array;
    }

    @Override
    public void finishComposingText() {
        finishComposingText(true);
    }

    private void finishComposingText(boolean commit) {
        InputConnection ic = getCurrentInputConnection();
        // Held cells aren't in the text yet, so they're written even when
        // composing text is left as it is.
        if (holdingCells && cells.size() > 1 && ic != null) {
            commitHeldCells(ic);
        }
        if (composingText.length() > 0) {
            if (predictionOn && commit) {
                ic.commitText(composingText, 1);
            }
            composingText.setLength(0);
        }
        cells.clear();
    }

    private void setCells(byte dots) {
        if (cells.size() == 0) {
            cells.add((byte) 0);
        }
        cells.add(dots);
    }

    /**
     * Return the difference between to strings so that the user knows what
     * change occurred to the input. If str2 is completely unique to str1 then
     * return the entire string as the input has totally changed. Otherwise
     * return from the point of difference to end of str2 which represents the
     * new text that the user should know about.
     * 
     * @param str1
     *            The old text.
     * @param str2
     *            The new text.
     */
    private static String stringDifference(String str1, String str2) {
        int i = -1;
        while (++i < Math.min(str1.length(), str2.length())
                && Character.toLowerCase(str1.charAt(i)) == Character
                        .toLowerCase(str2.charAt(i))) {
        }
        return i >= str2.length() ? str2 : str2.substring(i, str2.length());
    }

    private void updateShiftState() {
        caps = 0;
        EditorInfo editorInfo = getCurrentInputEditorInfo();
        if (editorInfo != null && editorInfo.inputType != InputType.TYPE_NULL) {
            caps = getCurrentInputConnection().getCursorCapsMode(
                    editorInfo.inputType);
        }
    }

    @Override
    public void commitText(String text, int newCursorPosition) {
        finishComposingText();
        InputConnection ic = getCurrentInputConnection();
        if (selectAll) {
            toggleMark();
            selectAll = false;
        }
        updateShiftState();
        text = capitalise(text.subSequence(0, text.length())).toString();
        ic.commitText(text, newCursorPosition);
    }

    @Override
    public void pasteText(String text) {
        finishComposingText();
        InputConnection ic = getCurrentInputConnection();
        if (selectAll) {
            toggleMark();
            selectAll = false;
        }
        if (ic != null) {
            ic.commitText(text, 1);
        }
    }
}
