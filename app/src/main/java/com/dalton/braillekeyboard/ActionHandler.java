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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import android.Manifest;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.inputmethodservice.Keyboard;
import android.os.Process;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.InputMethodManager;

import com.dalton.braillekeyboard.EditingUtilities.Word;
import com.dalton.braillekeyboard.Options.GestureStyle;
import com.dalton.braillekeyboard.Options.KeyboardEcho;
import com.dalton.braillekeyboard.Options.KeyboardFeedback;
import com.dalton.braillekeyboard.Options.MisspellingFeedback;
import com.dalton.braillekeyboard.Pad.Swipe;
import com.dalton.braillekeyboard.SpellChecker.SpellingSuggestionsReadyListener;
import com.dalton.braillekeyboard.SpellChecker.Suggestion;

/**
 * ActionHandler handles actions from a View or other interface and performs the
 * appropriate logic before returning the results back to the calling View in
 * the form of a callback. This performs higher level logic than the
 * InputService itself and communicates directly with the InputService to
 * collaborate and solve the requests from the View.
 * 
 * A View should instantiate this class once upon initialisation and call it's
 * handleSwipe or handleCharacter methods to perform actions. Before such
 * activity the view shall set the IME listener by calling
 * setKeyboardListener(KeyboardListener listener) and also set the callback by
 * calling setCallback(OnActionListener callback). You should always call the
 * shutdown() method when you are done.
 * 
 * The callback is how the results are sent back to the View. The View should
 * implement the respective callbacks and implement them appropriate to their
 * View and user interface. See ActionHandler.OnActionListener for details.
 */
public class ActionHandler {
    // The maximum time between two identical swipe patterns which constitutes a
    // double swipe.
    private static final long DOUBLE_TOUCH_THRESHOLD = 1300;

    /**
     * Listener for handling the results of requests to the input methods. You
     * should implement these callbacks in your View and display the results to
     * the user.
     */
    public interface OnActionListener {
        /**
         * Deliver a string of text to the view as output of a certain action
         * that was performed. This might be some sort of message, a key name to
         * echo or some other text. Your UI should communicate this to the user
         * somehow in the form of audible or visual representation whatever is
         * appropriate for the use case.
         * 
         * @param format
         *            Format string to be used to display the message.
         * @param text
         *            Any text of the message.
         * @param isPasswordField
         *            True if it should be displayed with the same rules of
         *            showing passwords.
         */
        void onText(String format, String text, boolean isPasswordField);

        void onText(String format, String text, boolean isPasswordField,
                int mode);

        /**
         * Called when a notification should be delivered to the user.
         * 
         * @param vibrate
         *            true if the device should be vibrated for this
         *            notification.
         * @param sound
         *            The sound for the action, or null for no sound.
         */
        void onNotify(boolean vibrate, Earcons.Sound sound);

        /**
         * Called when the user should be alerted to something that isn't the
         * result of a key press, whatever keyboard feedback they chose.
         * 
         * @param vibrate
         *            true if the device should be vibrated for this alert.
         * @param sound
         *            The sound for the alert, or null for no sound.
         */
        void onAlert(boolean vibrate, Earcons.Sound sound);

        /**
         * Called when dots 7 and 8 should be set in the View.
         * 
         * @param dot7
         *            Whether dot7 is pressed.
         * @param dot8
         *            Whether dot8 is pressed.
         */
        void onSetDots(boolean dot7, boolean dot8);

        /**
         * Called when the View should update it's Locale. This is generally
         * called when the Braille table is changed because there is the
         * possibility for language change.
         */
        void onSetLocale(Locale locale);

        /**
         * Called when the View should shrink itself.
         */
        void onShrink();

        /**
         * Called when the View should update the state of it's privacy mode.
         */
        void onPrivacy();

        void onShutup();

        /**
         * Called to show the keyboard menu on screen, for screen reader
         * users to explore.
         *
         * @return false if it can't be shown, such as when no screen reader
         *         is on. The menu is spoken instead then.
         */
        boolean onShowMenu(KeyboardMenu.Model model,
                KeyboardMenu.OnCloseListener listener);
    }

    /**
     * Representation of varying textual granularities from the smallest level
     * character up until the entire text.
     */
    private enum Granularity {
        CHARACTER, WORD, LINE, ALL;
    }

    /**
     * Representation of the currently available edit actions that can be
     * performed on a selection of text.
     */
    private enum EditAction {
        SELECT_ALL(R.string.select_all), COPY(android.R.string.copy), CUT(
                android.R.string.cut), PASTE(android.R.string.paste), SPEAK(
                R.string.speak_selection), DELETE(R.string.delete_selection);

        // The Android resource for the text UI string for this action.
        public final int resource;

        EditAction(int resource) {
            this.resource = resource;
        }

        // Find the position of this action in the enum values() array.
        private int getIndexOfThis() {
            EditAction[] values = EditAction.values();
            int i;
            for (i = 0; i < values.length; i++) {
                if (this == values[i]) {
                    break;
                }
            }
            return i;
        }

        /**
         * Move in order to the next EditAction in the enum list. If we are at
         * the end of the list it will wrap.
         * 
         * @return The new EditAction instance.
         */
        public EditAction next(ClipboardManager clipboard) {
            int i = getIndexOfThis();

            if (++i == values().length) {
                i = 0; // point at first item in list.
            }

            if (values()[i] == PASTE) {
                boolean canPaste;
                // Check that there is text on the clipboard so it makes sense
                // showing paste.
                if (!(clipboard.hasPrimaryClip())) {
                    canPaste = false;
                } else {
                    // This enables the paste menu item, since the clipboard
                    // contains plain text.
                    canPaste = true;
                }
                if (!canPaste) {
                    if (++i == values().length) {
                        i = 0; // Point at start if we exceed the end
                    }
                }
            }

            return values()[i];
        }
    }

    /**
     * The reading granularities cycled by TalkBack's three finger left and
     * right swipes. One finger up and down swipes move by the current one,
     * or through the clipboard history or spelling suggestions.
     */
    private enum ReadingGranularity {
        CHARACTER(R.string.granularity_characters, Granularity.CHARACTER), WORD(
                R.string.granularity_words, Granularity.WORD), LINE(
                R.string.granularity_lines, Granularity.LINE), CLIPBOARD(
                R.string.granularity_clipboard, null), SPELLING(
                R.string.granularity_spelling, null);

        public final int resource;
        public final Granularity granularity;

        ReadingGranularity(int resource, Granularity granularity) {
            this.resource = resource;
            this.granularity = granularity;
        }
    }

    /**
     * Items of the keyboard menu opened with a three finger swipe up. It
     * gives TalkBack gesture users the features that have no TalkBack
     * gesture. Most items perform the equivalent classic gesture. With a
     * screen reader on the menu is shown on screen, where settings show
     * their value and change in place, otherwise it is spoken.
     */
    private enum MenuItem {
        READ_ALL(R.string.menu_read_all, 0, Swipe.HOLD_SIX_UP),
        SWITCH_GRADE(R.string.menu_switch_grade, R.string.menu_braille_type,
                Swipe.HOLD_THREE_RIGHT),
        SWITCH_TABLE(R.string.menu_switch_table, R.string.menu_braille_table,
                Swipe.HOLD_THREE_DOWN),
        VOICE_INPUT(R.string.menu_voice_input, 0, null),
        EMOJI(R.string.menu_emoji, 0, null),
        SHRINK_KEYBOARD(R.string.menu_shrink_keyboard, 0,
                Swipe.HOLD_ONE_LEFT),
        WORD_COUNT(R.string.menu_word_count, 0, Swipe.HOLD_ONE_DOWN),
        KEYBOARD_ECHO(R.string.menu_keyboard_echo,
                R.string.pref_echo_feedback_title, Swipe.TWO_DOWN),
        KEYBOARD_FEEDBACK(R.string.menu_keyboard_feedback,
                R.string.pref_keyboard_feedback_title, Swipe.ONE_DOWN),
        AUTO_CAPS(R.string.menu_auto_caps, R.string.pref_auto_caps_title,
                Swipe.HOLD_ONE_UP),
        AUTO_CORRECT(R.string.menu_auto_correct,
                R.string.pref_auto_correct_title, null),
        SPEAK_PASSWORDS(R.string.menu_speak_passwords,
                R.string.speak_passwords, Swipe.HOLD_SIX_DOWN),
        PRIVACY(R.string.menu_privacy, R.string.pref_privacy_title,
                Swipe.FOUR_UP),
        GESTURE_PRACTICE(R.string.menu_gesture_practice,
                R.string.pref_gesture_practice_title, null),
        TUTORIAL(R.string.menu_start_tutorial, 0, null),
        SETTINGS(R.string.menu_settings, 0, null),
        HELP(R.string.menu_help, 0, null);

        public final int resource;
        // The name of a setting, shown with its value in the on screen
        // menu, or 0 for items that are actions.
        public final int setting;
        // The classic gesture performing this item, if any.
        public final Swipe swipe;

        MenuItem(int resource, int setting, Swipe swipe) {
            this.resource = resource;
            this.setting = setting;
            this.swipe = swipe;
        }
    }

    private final ClipboardManager clipboard;
    private final InputMethodManager inputManager;
    private final SpellChecker spellChecker;
    private final VoiceInput voiceInput = new VoiceInput();

    private EditAction editAction = EditAction.COPY;
    private ReadingGranularity readingGranularity = ReadingGranularity.CHARACTER;
    private final EmojiSearch emojiSearch;
    // Whether emoji are open, taking typing and the gestures to move.
    private boolean emojiOpen;
    // The group browsed, an index into EmojiSearch.GROUP_NAMES.
    private int emojiGroup;
    // The cells of the emoji search typed, if any.
    private final List<Byte> emojiCells = new ArrayList<Byte>();
    // The emoji of the group, or those found by the search.
    private List<EmojiSearch.Emoji> emojiList =
            new ArrayList<EmojiSearch.Emoji>();
    private int emojiPosition;
    private final ClipboardHistory clipboardHistory;
    // The clipboard history item last read, or -1 before the first.
    private int clipboardPosition = -1;
    // Index into MenuItem.values() while the spoken menu is open, else -1.
    private int menuPosition = -1;
    // The running tutorial, if any.
    private Tutorial tutorial;
    private long lastTouchTime = 0; // Time screen was last touched.
    private Swipe lastSwipe = Swipe.NONE; // Type of last gesture.
    private KeyboardListener listener;
    private OnActionListener callback;
    private int directionThroughSuggestionList;
    private SpellChecker.Direction spellingDirection;
    private Suggestion spellingSuggestion;
    private final AutoCorrect autoCorrect;
    // The cursor when moving or reading last spoke the text at it, else -1.
    // Deleting while the cursor is still there deletes that text rather
    // than the text before the cursor.
    private int focusCursor = -1;
    // The last auto-correction, undone by deleting the space right after it.
    private String correctedFrom;
    private String correctedTo;
    // Words the user restored after they were corrected, left alone since.
    private final Set<String> keptWords = new HashSet<String>();

    /**
     * Create a new ActionHandler for the given context.
     * 
     * @param context
     *            The application context.
     */
    public ActionHandler(Context context) {
        inputManager = (InputMethodManager) context
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        clipboard = (ClipboardManager) context
                .getSystemService(Context.CLIPBOARD_SERVICE);
        spellChecker = new SpellChecker(context);
        autoCorrect = new AutoCorrect(context);
        emojiSearch = EmojiSearch.get(context);
        clipboardHistory = ClipboardHistory.get(context);
    }

    /**
     * Set the callback to deliver results to the View interracting with this
     * instance.
     * 
     * @param callback
     *            The View's implementation of ActionHandler.OnActionListener
     *            listening for updates.
     */
    public void setCallback(OnActionListener callback) {
        this.callback = callback;
    }

    /**
     * Set the listener so that the ActionHandler can communicate with the
     * underlying IME.
     * 
     * @param listener
     *            The KeyboardListener for the current input session.
     */
    public void setKeyboardListener(KeyboardListener listener) {
        this.listener = listener;
    }

    /**
     * Releases system resources. This should be called just before the
     * interracting View gets destroyed.
     */
    public void shutdown() {
        voiceInput.destroy();
        spellChecker.destroy();
        autoCorrect.destroy();
    }

    /**
     * Handle swipe actions delivered from the interracting View.
     * 
     * Each View should deliver a swipe action as defined by the generic
     * Pad.Swipe type. This method will perform the appropriate action for the
     * received Swipe gesture. If need be the appropriate callbacks will be
     * invoked.
     * 
     * @param context
     *            The application context.
     * @param value
     *            The Swipe value from the View.
     * @return true if the Swipe was handled otherwise false.
     */
    public boolean handleSwipe(Context context, Swipe value) {
        // Disable all swipes while voice input is in progress.
        if (voiceInput.isListening()) {
            return true;
        }

        value = normaliseSwipe(value);
        boolean fastDoubleSwipe = fastDoubleSwipe(value, DOUBLE_TOUCH_THRESHOLD);

        // The tutorial checks gestures rather than doing them.
        if (value != Swipe.NONE && tutorial != null) {
            respond(tutorial.onSwipe(context, value));
            return true;
        }
        // Practising gestures only describes them. Opening settings still
        // works, so there is always a way to turn practice off.
        if (value != Swipe.NONE && GesturePractice.isOn(context)
                && !(value == Swipe.FIVE_UP && fastDoubleSwipe)) {
            callback.onNotify(true, Earcons.Sound.MOVE);
            speak(GesturePractice.describe(context, value));
            return true;
        }
        if (emojiOpen && handleEmojiSwipe(context, value)) {
            lastSwipe = value;
            return true;
        }
        return performSwipe(context, value, fastDoubleSwipe);
    }

    // Does what a classic gesture does.
    private boolean performSwipe(Context context, Swipe value,
            boolean fastDoubleSwipe) {
        String message = null;
        boolean notify = true;
        boolean setDots = false;
        boolean considerPassword = false;
        // states for dots 7 and 8
        boolean dots[] = { false, false };

        switch (value) {
        case ONE_LEFT:
            moveLeft(context, Granularity.CHARACTER);
            break;
        case ONE_RIGHT:
            moveRight(context, Granularity.CHARACTER);
            break;
        case ONE_DOWN:
            KeyboardFeedback feedback = KeyboardFeedback.valueOf(Integer
                    .parseInt(Options.getStringPreference(context,
                            R.string.pref_keyboard_feedback_key,
                            KeyboardFeedback.ALL.getValue())));
            feedback = KeyboardFeedback.next(feedback);
            Options.writeStringPreference(context,
                    R.string.pref_keyboard_feedback_key, feedback.getValue());
            message = context.getString(feedback.resource);
            break;
        case ONE_UP:
            message = getInput(Granularity.CHARACTER);
            focusCursor = listener.getCursor();
            considerPassword = true;
            break;
        case TWO_LEFT:
            moveLeft(context, Granularity.WORD);
            break;
        case TWO_RIGHT:
            moveRight(context, Granularity.WORD);
            break;
        case TWO_UP:
            message = getInput(Granularity.WORD);
            focusCursor = listener.getCursor();
            considerPassword = true;
            break;
        case TWO_DOWN:
            KeyboardEcho echo = KeyboardEcho.valueOf(Integer.parseInt(Options
                    .getStringPreference(context,
                            R.string.pref_echo_feedback_key,
                            KeyboardEcho.CHARACTER.getValue())));
            echo = KeyboardEcho.next(echo);
            Options.writeStringPreference(context,
                    R.string.pref_echo_feedback_key, echo.getValue());
            message = context.getString(echo.resource);
            break;
        case THREE_LEFT:
            moveLeft(context, Granularity.LINE);
            break;
        case THREE_RIGHT:
            moveRight(context, Granularity.LINE);
            break;
        case THREE_UP:
            message = getInput(Granularity.LINE);
            focusCursor = listener.getCursor();
            considerPassword = true;
            break;
        case THREE_DOWN:
            if (listener.getDots() == 8) {
                setDots = true;
                dots[0] = true;
            } else {
                message = context.getString(R.string.unknown_character);
            }
            break;
        case FOUR_LEFT:
            backspace(context, Granularity.CHARACTER, fastDoubleSwipe);
            break;
        case FOUR_RIGHT:
            if (fastDoubleSwipe) {
                if (handleDoubleSpace(context)) {
                    break;
                }
            }
            typeCharacter(context, (int) ' ', " ");
            break;
        case FOUR_DOWN: // newline / enter
            typeCharacter(context, Keyboard.KEYCODE_DONE,
                    context.getString(R.string.newline));
            break;
        case FOUR_UP:
            Options.switchBooleanPreference(context, R.string.pref_privacy_key,
                    Boolean.parseBoolean(context
                            .getString(R.string.pref_privacy_default)));
            callback.onPrivacy();
            message = Options.getBooleanPreference(context,
                    R.string.pref_privacy_key, Boolean.parseBoolean(context
                            .getString(R.string.pref_privacy_default))) ? context
                    .getString(R.string.privacy_enabled) : context
                    .getString(R.string.privacy_disabled);
            break;
        case FIVE_LEFT:
            backspace(context, Granularity.WORD, fastDoubleSwipe);
            break;
        case FIVE_DOWN:
            if (fastDoubleSwipe) {
                message = context.getString(R.string.show_input_switcher);
                inputManager.showInputMethodPicker();
            } else {
                message = context.getString(R.string.swipe_confirm_input);
            }
            break;
        case FIVE_UP:
            if (fastDoubleSwipe) {
                callback.onSetLocale(Locale.getDefault());
                message = context.getString(R.string.show_settings);
                Intent intent = new Intent(context, PreferenceIME.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
            } else {
                message = context.getString(R.string.swipe_confirm_settings);
            }
            break;
        case SIX_LEFT:
            backspace(context, Granularity.LINE, fastDoubleSwipe);
            break;
        case SIX_RIGHT:
            nextAction(context);
            break;
        case SIX_UP:
            selectAction(context);
            break;
        case SIX_DOWN:
            if (listener.getDots() == 8) {
                setDots = true;
                dots[1] = true;
            } else {
                message = context.getString(R.string.unknown_character);
            }
            break;
        case HOLD_SIX_LEFT:
            moveLeft(context, Granularity.ALL);
            break;
        case HOLD_SIX_RIGHT:
            moveRight(context, Granularity.ALL);
            break;
        case HOLD_SIX_DOWN:
            boolean echoPassword = Options.switchBooleanPreference(context,
                    R.string.pref_echo_passwords_key, false);
            message = echoPassword ? context
                    .getString(R.string.speak_passwords) : context
                    .getString(R.string.no_password_echo);
            break;
        case HOLD_SIX_UP:
            message = getInput(Granularity.ALL);
            considerPassword = true;
            break;
        case HOLD_THREE_LEFT:
            backspace(context, Granularity.ALL, fastDoubleSwipe);
            break;
        case HOLD_THREE_RIGHT:
            int brailleType = listener.switchBrailleType();
            message = brailleType == 8 ? context
                    .getString(R.string.grade_computer) : context
                    .getString(R.string.grade_literary);
            callback.onSetLocale(listener.getLocale());
            break;
        case HOLD_THREE_DOWN:
            message = listener.switchTable();
            message = message == null ? context
                    .getString(R.string.no_braille_table) : message;
            callback.onSetLocale(listener.getLocale());
            break;
        case HOLD_THREE_UP:
            doVoiceInput(context, fastDoubleSwipe);
            break;
        case HOLD_ONE_RIGHT:
            message = context
                    .getString(listener.toggleMark() ? R.string.set_mark
                            : R.string.unset_mark);
            break;
        case HOLD_ONE_LEFT:
            message = context.getString(R.string.keyboard_shrink);
            callback.onShrink();
            break;
        case HOLD_ONE_DOWN:
            CharSequence text = listener.getAllText().text;
            if (text != null) {
                message = String.format(context.getString(R.string.word_count),
                        EditingUtilities.lineCount(text),
                        EditingUtilities.wordCount(text),
                        EditingUtilities.characterCount(text));
            }
            break;
        case HOLD_ONE_UP:
            Options.switchBooleanPreference(context,
                    R.string.pref_auto_caps_key, Boolean.parseBoolean(context
                            .getString(R.string.pref_auto_caps_default)));
            message = Options.getBooleanPreference(context,
                    R.string.pref_auto_caps_key, Boolean.parseBoolean(context
                            .getString(R.string.pref_auto_caps_default))) ? context
                    .getString(R.string.auto_caps_enabled) : context
                    .getString(R.string.auto_caps_disabled);
            break;
        case HOLD_FOUR_LEFT:
            doSpellCheck(context, SpellChecker.Direction.LEFT, 0,
                    listener.getCursor());
            break;
        case HOLD_FOUR_RIGHT:
            doSpellCheck(context, SpellChecker.Direction.RIGHT, 0,
                    listener.getCursor());
            break;
        case HOLD_FOUR_DOWN:
            nextSpellCheckSuggestion(context);
            break;
        case HOLD_FOUR_UP:
            previousSpellCheckSuggestion(context);
            break;
        case NONE:
            return false;
        default:
            notify = false;
        }

        // Invoke the notification callback
        callback.onNotify(notify, notify ? soundFor(value) : null);
        if (message != null) {
            // Only invoke onText callback if there is a message to send i.e. it
            // wasn't already handled.
            callback.onText("%s", message,
                    considerPassword ? listener.isPasswordField() : false);
        }

        if (setDots) { // Dots 7 or 8 were triggered
            callback.onSetDots(dots[0], dots[1]);
        }

        lastSwipe = value; // update the last swipe
        return true;
    }

    /**
     * Handle typing a Braille character into the underlying IME. The character
     * is delivered as a byte value representing the dot pattern and will be
     * converted and written as a standard textual character by the IME.
     * 
     * @param context
     *            The application context.
     * @param value
     *            The byte value which represents the dot pattern to type. This
     *            is a bitstring that represents a Braille pattern where dot 8
     *            is represented by the MSB and dot 1 by the LSB. A value of 0
     *            means no dots are present and a value of 0b11111111 means all
     *            8 dots are pressed.
     */
    public void handleCharacter(Context context, byte value) {
        // Can't type while voice input is in progress.
        if (voiceInput.isListening()) {
            return;
        }

        lastSwipe = Swipe.NONE;
        correctedFrom = null;
        if (menuPosition >= 0) {
            callback.onText("%s",
                    context.getString(R.string.menu_instructions), false);
            return;
        }
        if (tutorial != null) {
            respond(tutorial.onCell(context, value));
            callback.onSetDots(false, false);
            return;
        }
        // While emoji are open braille is typed into the emoji search.
        if (emojiOpen) {
            typeEmojiSearch(context, value);
            callback.onSetDots(false, false);
            return;
        }
        String result;
        if ((result = listener.handleTypedCharacter(value)) == null) {
            // IME couldn't handle the dot pattern propergate the error to the
            // callback.
            callback.onNotify(false, Earcons.Sound.ERROR);
            callback.onText("%s",
                    context.getString(R.string.unknown_character), false);
        } else {
            callback.onNotify(true, Earcons.Sound.TYPE);

            // Decide what to deliver to the callback such as a key echo or
            // autocompletion string.
            String character = echoCharacter(context, result);
            result = character == null ? "" : character;
            if (!(result = result.trim()).equals("")) {
                callback.onText("%s", result.toString(),
                        listener.isPasswordField());
            }
        }

        // dots 7 and 8 should now be unset
        callback.onSetDots(false, false);
    }

    /**
     * Handle a gesture of the TalkBack braille keyboard. See TalkBackGesture.
     *
     * @param context
     *            The application context.
     * @param action
     *            The recognised TalkBack action, or null if the gesture has
     *            none.
     * @param directions
     *            The direction of each dot, to describe the gesture in
     *            gesture practice.
     */
    public void handleTalkBackAction(Context context,
            TalkBackGesture.Action action, byte[] directions) {
        if (voiceInput.isListening()) {
            return;
        }
        lastSwipe = Swipe.NONE;
        if (menuPosition >= 0) {
            if (action != null) {
                handleMenuAction(context, action);
            }
            return;
        }
        // The tutorial checks gestures rather than doing them, except opening
        // the menu, which has the item to stop the tutorial.
        if (tutorial != null
                && (action != TalkBackGesture.Action.HELP_AND_OTHER_ACTIONS
                        || tutorial.expects(action))) {
            respond(tutorial.onAction(context, action, directions));
            return;
        }
        // Practising gestures only describes them, except opening the menu
        // which has the item to stop practising.
        if (GesturePractice.isOn(context)
                && action != TalkBackGesture.Action.HELP_AND_OTHER_ACTIONS) {
            callback.onNotify(true, Earcons.Sound.MOVE);
            speak(GesturePractice.describe(context, action, directions));
            return;
        }
        if (action == null) {
            return;
        }
        if (emojiOpen && handleEmojiAction(context, action)) {
            return;
        }
        if (readingGranularity == ReadingGranularity.SPELLING
                && handleSpellingAction(context, action)) {
            callback.onNotify(true, Earcons.Sound.SELECT);
            return;
        }
        if (readingGranularity == ReadingGranularity.CLIPBOARD
                && handleClipboardAction(context, action)) {
            return;
        }

        callback.onNotify(true, soundFor(action));
        switch (action) {
        case MOVE_CURSOR_BACKWARD:
            moveLeft(context, readingGranularity.granularity);
            break;
        case MOVE_CURSOR_FORWARD:
            moveRight(context, readingGranularity.granularity);
            break;
        case ADD_SPACE:
            typeCharacter(context, (int) ' ', " ");
            break;
        case DELETE_CHARACTER:
            backspace(context, Granularity.CHARACTER, false);
            break;
        case SUBMIT_TEXT:
            // The keyboard stays open, as in TalkBack's braille keyboard, so
            // the next message can be typed straight away. Apps that are done
            // with the keyboard, such as after a search, hide it themselves.
            if (!listener.performEditorAction()) {
                speak(context.getString(R.string.no_editor_action));
            }
            break;
        case HIDE_KEYBOARD:
            listener.hideKeyboard();
            break;
        case ADD_NEWLINE:
            addNewline(context);
            break;
        case DELETE_WORD:
            backspace(context, Granularity.WORD, false);
            break;
        case HELP_AND_OTHER_ACTIONS:
            openMenu(context);
            break;
        case SWITCH_KEYBOARD:
            listener.switchToNextKeyboard();
            break;
        case NEXT_GRANULARITY:
            changeGranularity(context, 1);
            break;
        case PREVIOUS_GRANULARITY:
            changeGranularity(context, -1);
            break;
        case PREVIOUS_CHARACTER:
            moveLeft(context, Granularity.CHARACTER);
            break;
        case NEXT_CHARACTER:
            moveRight(context, Granularity.CHARACTER);
            break;
        case PREVIOUS_WORD:
            moveLeft(context, Granularity.WORD);
            break;
        case NEXT_WORD:
            moveRight(context, Granularity.WORD);
            break;
        case PREVIOUS_LINE:
            moveLeft(context, Granularity.LINE);
            break;
        case NEXT_LINE:
            moveRight(context, Granularity.LINE);
            break;
        case START_OF_TEXT:
            moveLeft(context, Granularity.ALL);
            break;
        case END_OF_TEXT:
            moveRight(context, Granularity.ALL);
            break;
        case SELECT_PREVIOUS_CHARACTER:
            extendSelection(context, Granularity.CHARACTER, false);
            break;
        case SELECT_NEXT_CHARACTER:
            extendSelection(context, Granularity.CHARACTER, true);
            break;
        case SELECT_PREVIOUS_WORD:
            extendSelection(context, Granularity.WORD, false);
            break;
        case SELECT_NEXT_WORD:
            extendSelection(context, Granularity.WORD, true);
            break;
        case SELECT_PREVIOUS_LINE:
            extendSelection(context, Granularity.LINE, false);
            break;
        case SELECT_NEXT_LINE:
            extendSelection(context, Granularity.LINE, true);
            break;
        case SELECT_TO_START:
            extendSelection(context, Granularity.ALL, false);
            break;
        case SELECT_TO_END:
            extendSelection(context, Granularity.ALL, true);
            break;
        case SELECT_ALL:
            listener.finishComposingText();
            if (listener.performContextMenuAction(android.R.id.selectAll)) {
                speak(context.getString(R.string.selected_all));
            }
            break;
        case CUT:
            clipboardAction(context, android.R.id.cut, R.string.cut_text,
                    R.string.cut_error);
            break;
        case COPY:
            clipboardAction(context, android.R.id.copy, R.string.copied,
                    R.string.copy_error);
            break;
        case PASTE:
            clipboardAction(context, android.R.id.paste, R.string.pasted,
                    R.string.paste_error);
            break;
        default:
        }
    }

    private static Earcons.Sound soundFor(TalkBackGesture.Action action) {
        switch (action) {
        case ADD_SPACE:
            return Earcons.Sound.SPACE;
        case DELETE_CHARACTER:
        case DELETE_WORD:
        case CUT:
            return Earcons.Sound.DELETE;
        case ADD_NEWLINE:
            return Earcons.Sound.NEWLINE;
        case SUBMIT_TEXT:
            return Earcons.Sound.SUBMIT;
        case HELP_AND_OTHER_ACTIONS:
            return Earcons.Sound.MENU_OPEN;
        case HIDE_KEYBOARD:
        case SWITCH_KEYBOARD:
            return Earcons.Sound.MENU_CLOSE;
        case NEXT_GRANULARITY:
        case PREVIOUS_GRANULARITY:
            return Earcons.Sound.TOGGLE;
        case SELECT_PREVIOUS_CHARACTER:
        case SELECT_NEXT_CHARACTER:
        case SELECT_PREVIOUS_WORD:
        case SELECT_NEXT_WORD:
        case SELECT_PREVIOUS_LINE:
        case SELECT_NEXT_LINE:
        case SELECT_TO_START:
        case SELECT_TO_END:
        case SELECT_ALL:
        case COPY:
        case PASTE:
            return Earcons.Sound.SELECT;
        default:
            return Earcons.Sound.MOVE;
        }
    }

    private static Earcons.Sound soundFor(Swipe swipe) {
        switch (swipe) {
        case FOUR_RIGHT:
            return Earcons.Sound.SPACE;
        case FOUR_LEFT:
        case FIVE_LEFT:
        case SIX_LEFT:
        case HOLD_THREE_LEFT:
            return Earcons.Sound.DELETE;
        case FOUR_DOWN:
            return Earcons.Sound.NEWLINE;
        case ONE_DOWN:
        case TWO_DOWN:
        case FOUR_UP:
        case HOLD_SIX_DOWN:
        case HOLD_ONE_UP:
        case HOLD_THREE_RIGHT:
        case HOLD_THREE_DOWN:
            return Earcons.Sound.TOGGLE;
        case HOLD_ONE_RIGHT:
        case SIX_RIGHT:
        case SIX_UP:
            return Earcons.Sound.SELECT;
        default:
            return Earcons.Sound.MOVE;
        }
    }

    /**
     * Returns true if the spoken menu is open. Typing is disabled meanwhile.
     */
    public boolean isMenuOpen() {
        return menuPosition >= 0;
    }

    private void speak(String message) {
        callback.onText("%s", message, false);
    }

    // Says how the user did in the tutorial, which ends after the last step.
    private void respond(Tutorial.Response response) {
        callback.onNotify(true, response.right ? Earcons.Sound.SELECT
                : Earcons.Sound.ERROR);
        speak(response.message);
        if (tutorial.isFinished()) {
            tutorial = null;
        }
    }

    private void startTutorial(Context context) {
        tutorial = new Tutorial(GestureStyle.get(context));
        speak(tutorial.start(context));
    }

    // Cut, copy or paste the real text selection like TalkBack does.
    private void clipboardAction(Context context, int id, int success,
            int error) {
        listener.finishComposingText();
        int[] range = listener.getSelectionRange();
        if (id != android.R.id.paste
                && (range == null || range[0] == range[1])) {
            speak(context.getString(R.string.nothing_selected));
            return;
        }
        speak(context.getString(listener.performContextMenuAction(id) ? success
                : error));
    }

    // Moves the focus end of the selection by the given granularity, keeping
    // the other end anchored, and speaks the text that was selected or
    // unselected.
    private void extendSelection(Context context, Granularity granularity,
            boolean forward) {
        listener.finishComposingText();
        int[] range = listener.getSelectionRange();
        if (range == null) {
            return;
        }
        int anchor = range[0];
        int focus = range[1];

        // Move a collapsed cursor from the focus with the movement helpers.
        listener.setSelection(focus);
        switch (granularity) {
        case CHARACTER:
            if (forward) {
                EditingUtilities.moveToNextCharacter(listener);
            } else {
                EditingUtilities.moveToPreviousCharacter(listener);
            }
            break;
        case WORD:
            if (forward) {
                EditingUtilities.moveToNextWord(listener);
            } else {
                EditingUtilities.moveToPreviousWord(listener);
            }
            break;
        case LINE:
            if (forward) {
                EditingUtilities.moveToNextLine(listener);
            } else {
                EditingUtilities.moveToPreviousLine(listener);
            }
            break;
        default:
            if (forward) {
                EditingUtilities.moveToEnd(listener);
            } else {
                EditingUtilities.moveToHome(listener);
            }
        }
        int newFocus = listener.getCursor();
        listener.selectRange(anchor, newFocus);

        if (newFocus == focus || newFocus < 0) {
            speak(context.getString(forward ? R.string.end_of_text
                    : R.string.start_of_text));
            return;
        }
        ExtractedText text = listener.getAllText();
        if (text == null || text.text == null) {
            return;
        }
        int start = Math.max(0, Math.min(focus, newFocus) - text.startOffset);
        int end = Math.min(text.text.length(), Math.max(focus, newFocus)
                - text.startOffset);
        if (start >= end) {
            return;
        }
        String changed = text.text.subSequence(start, end).toString();
        boolean selecting = Math.abs(newFocus - anchor) > Math.abs(focus
                - anchor);
        callback.onText(context.getString(selecting ? R.string.text_selected
                : R.string.text_unselected), changed, listener.isPasswordField());
    }

    private void changeGranularity(Context context, int step) {
        ReadingGranularity[] values = ReadingGranularity.values();
        int index = readingGranularity.ordinal();
        do {
            index = (index + step + values.length) % values.length;
        } while (!isAvailable(values[index]));
        readingGranularity = values[index];
        String message = context.getString(readingGranularity.resource);

        // Each visit reads the history from the top.
        clipboardPosition = -1;
        if (readingGranularity == ReadingGranularity.CLIPBOARD) {
            // Copied while the keyboard wasn't running.
            clipboardHistory.addCurrentClip();
            if (clipboardHistory.getItems().isEmpty()) {
                message = context.getString(R.string.clipboard_history_empty);
            }
        }
        speak(message);
    }

    private boolean isAvailable(ReadingGranularity granularity) {
        switch (granularity) {
        case SPELLING:
            return spellChecker.isSpellCheckAvailable();
        case CLIPBOARD:
            return clipboardHistory.isEnabled();
        default:
            return true;
        }
    }

    /**
     * Opens or closes emoji when dots 1 and 4 are held still, in every
     * gesture style.
     *
     * @return false if the hold should be typed as a cell instead, such as
     *         in the tutorial.
     */
    public boolean handleEmojiShortcut(Context context) {
        if (voiceInput.isListening()) {
            return true;
        }
        if (menuPosition >= 0 || tutorial != null) {
            return false;
        }
        lastSwipe = Swipe.NONE;
        if (GesturePractice.isOn(context)) {
            callback.onNotify(true, Earcons.Sound.MOVE);
            speak(context.getString(R.string.practice_emoji_shortcut));
            return true;
        }
        toggleEmoji(context);
        return true;
    }

    // Opens emoji at the group last browsed, or closes them.
    private void toggleEmoji(Context context) {
        emojiCells.clear();
        if (emojiOpen) {
            emojiOpen = false;
            callback.onNotify(true, Earcons.Sound.MENU_CLOSE);
            speak(context.getString(R.string.emoji_closed));
            return;
        }
        // A contracted word still being typed goes to the text first.
        listener.finishComposingText();
        emojiOpen = true;
        // First, as reading the emoji names can take a moment.
        callback.onNotify(true, Earcons.Sound.MENU_OPEN);
        showEmojiGroup();
        speak(String.format(context.getString(R.string.emoji_opened),
                describeEmojiGroup(context)));
    }

    private void showEmojiGroup() {
        emojiList = emojiSearch.getGroup(listener.getLocale(), emojiGroup);
        emojiPosition = 0;
    }

    // The group's name and its first emoji, as heard when it is chosen.
    private String describeEmojiGroup(Context context) {
        return String.format(context.getString(R.string.emoji_group),
                context.getString(EmojiSearch.GROUP_NAMES[emojiGroup]),
                describeEmoji(context));
    }

    // The emoji at the position, for example "smiling face, 3 of 40".
    private String describeEmoji(Context context) {
        if (emojiList.isEmpty()) {
            return String.format(context.getString(R.string.emoji_none),
                    getEmojiQuery());
        }
        String emoji = String.format(context.getString(R.string.list_item),
                emojiList.get(emojiPosition).name, emojiPosition + 1,
                emojiList.size());
        if (emojiCells.isEmpty()) {
            return emoji;
        }
        return String.format(context.getString(R.string.emoji_result),
                getEmojiQuery(), emoji);
    }

    private void moveEmoji(Context context, int step) {
        if (!emojiList.isEmpty()) {
            emojiPosition = (emojiPosition + step + emojiList.size())
                    % emojiList.size();
        }
        callback.onNotify(true, Earcons.Sound.MOVE);
        speak(describeEmoji(context));
    }

    // Goes to the next or previous group, leaving any search.
    private void changeEmojiGroup(Context context, int step) {
        int groups = EmojiSearch.GROUP_NAMES.length;
        emojiGroup = (emojiGroup + step + groups) % groups;
        emojiCells.clear();
        showEmojiGroup();
        callback.onNotify(true, Earcons.Sound.TOGGLE);
        speak(describeEmojiGroup(context));
    }

    // Adds a typed cell to the emoji search and says the best emoji found.
    private void typeEmojiSearch(Context context, byte cell) {
        emojiCells.add(cell);
        if (!searchEmoji()) {
            emojiCells.remove(emojiCells.size() - 1);
            searchEmoji();
            callback.onNotify(false, Earcons.Sound.ERROR);
            speak(context.getString(R.string.unknown_character));
            return;
        }
        callback.onNotify(true,
                cell == 0 ? Earcons.Sound.SPACE : Earcons.Sound.TYPE);
        speak(describeEmoji(context));
    }

    // Deletes the last cell of the emoji search. Returns false if there is
    // no search.
    private boolean deleteEmojiCell(Context context) {
        if (emojiCells.isEmpty()) {
            return false;
        }
        emojiCells.remove(emojiCells.size() - 1);
        searchEmoji();
        callback.onNotify(true, Earcons.Sound.DELETE);
        speak(emojiCells.isEmpty() ? describeEmojiGroup(context)
                : describeEmoji(context));
        return true;
    }

    // Clears the emoji search, back to the group. Returns false if there is
    // no search.
    private boolean clearEmojiSearch(Context context) {
        if (emojiCells.isEmpty()) {
            return false;
        }
        emojiCells.clear();
        searchEmoji();
        callback.onNotify(true, Earcons.Sound.DELETE);
        speak(context.getString(R.string.emoji_search_cleared) + " "
                + describeEmojiGroup(context));
        return true;
    }

    // Writes the emoji heard to the text. Emoji stay open for the next one.
    private void insertEmoji(Context context) {
        if (emojiList.isEmpty()) {
            callback.onNotify(false, Earcons.Sound.ERROR);
            speak(describeEmoji(context));
            return;
        }
        EmojiSearch.Emoji emoji = emojiList.get(emojiPosition);
        listener.pasteText(emoji.emoji);
        if (!emojiCells.isEmpty()) {
            emojiCells.clear();
            searchEmoji();
        }
        callback.onNotify(true, Earcons.Sound.SELECT);
        speak(String.format(context.getString(R.string.emoji_inserted),
                emoji.name));
    }

    // Lists the emoji named by the cells typed, or the group without a
    // search. Returns false if the cells can't be translated.
    private boolean searchEmoji() {
        if (emojiCells.isEmpty()) {
            showEmojiGroup();
            return true;
        }
        String query = getEmojiQuery();
        if (query == null) {
            return false;
        }
        emojiList = emojiSearch.search(listener.getLocale(), query);
        emojiPosition = 0;
        return true;
    }

    // The search typed. Contractions are left out, as names are searched
    // as they are typed: with a contracted table the cells are read with
    // the uncontracted table of its language, so "s" is "s", not "so".
    private String getEmojiQuery() {
        Byte[] cells = emojiCells.toArray(new Byte[emojiCells.size()]);
        String letters = listener.backTranslate(cells, true);
        return letters != null ? letters : listener.backTranslate(cells,
                false);
    }

    // The TalkBack gestures while emoji are open, as in a reading
    // granularity: one finger up and down swipes go through the emoji and
    // three finger right and left swipes through the groups. One finger
    // left and right delete from and space the search, and two finger
    // swipes right and left insert the emoji and clear the search. Returns
    // false for gestures that keep their usual meaning.
    private boolean handleEmojiAction(Context context,
            TalkBackGesture.Action action) {
        switch (action) {
        case MOVE_CURSOR_BACKWARD:
            moveEmoji(context, -1);
            return true;
        case MOVE_CURSOR_FORWARD:
            moveEmoji(context, 1);
            return true;
        case PREVIOUS_GRANULARITY:
            changeEmojiGroup(context, -1);
            return true;
        case NEXT_GRANULARITY:
            changeEmojiGroup(context, 1);
            return true;
        case DELETE_CHARACTER:
            return deleteEmojiCell(context);
        case ADD_SPACE:
            if (emojiCells.isEmpty()) {
                return false;
            }
            typeEmojiSearch(context, (byte) 0);
            return true;
        case ADD_NEWLINE:
            insertEmoji(context);
            return true;
        case DELETE_WORD:
            return clearEmojiSearch(context);
        default:
            return false;
        }
    }

    // The classic gestures while emoji are open, like moving and reading by
    // character and word: dot 1 goes through the emoji and dot 2 through
    // the groups. Dot 4 down inserts the emoji, dot 4 left and right delete
    // from and space the search, and dot 5 left clears it. Returns false
    // for gestures that keep their usual meaning.
    private boolean handleEmojiSwipe(Context context, Swipe swipe) {
        switch (swipe) {
        case ONE_LEFT:
            moveEmoji(context, -1);
            return true;
        case ONE_RIGHT:
            moveEmoji(context, 1);
            return true;
        case ONE_UP:
            moveEmoji(context, 0);
            return true;
        case TWO_LEFT:
            changeEmojiGroup(context, -1);
            return true;
        case TWO_RIGHT:
            changeEmojiGroup(context, 1);
            return true;
        case TWO_UP:
            callback.onNotify(true, Earcons.Sound.MOVE);
            speak(emojiCells.isEmpty() ? describeEmojiGroup(context)
                    : describeEmoji(context));
            return true;
        case FOUR_DOWN:
            insertEmoji(context);
            return true;
        case FOUR_LEFT:
            return deleteEmojiCell(context);
        case FOUR_RIGHT:
            if (emojiCells.isEmpty()) {
                return false;
            }
            typeEmojiSearch(context, (byte) 0);
            return true;
        case FIVE_LEFT:
            return clearEmojiSearch(context);
        default:
            return false;
        }
    }

    // In the clipboard history granularity one finger up and down swipes
    // read the history, newest first, confirming a suggestion pastes the
    // item read and undoing one forgets it. Returns false for gestures that
    // keep their usual meaning.
    private boolean handleClipboardAction(Context context,
            TalkBackGesture.Action action) {
        List<String> items = clipboardHistory.getItems();
        clipboardPosition = Math.min(clipboardPosition, items.size() - 1);
        switch (action) {
        case MOVE_CURSOR_BACKWARD:
        case MOVE_CURSOR_FORWARD:
            callback.onNotify(true, Earcons.Sound.MOVE);
            if (items.isEmpty()) {
                speak(context.getString(R.string.clipboard_history_empty));
                return true;
            }
            if (action == TalkBackGesture.Action.MOVE_CURSOR_FORWARD) {
                clipboardPosition = (clipboardPosition + 1) % items.size();
            } else if (clipboardPosition <= 0) {
                clipboardPosition = items.size() - 1;
            } else {
                clipboardPosition--;
            }
            speak(String.format(context.getString(R.string.list_item),
                    items.get(clipboardPosition), clipboardPosition + 1,
                    items.size()));
            return true;
        case ADD_NEWLINE: // Confirm: paste the item.
            if (clipboardPosition < 0) {
                callback.onNotify(false, Earcons.Sound.ERROR);
                speak(context.getString(items.isEmpty()
                        ? R.string.clipboard_history_empty
                        : R.string.clipboard_choose));
                return true;
            }
            listener.pasteText(items.get(clipboardPosition));
            callback.onNotify(true, Earcons.Sound.SELECT);
            speak(context.getString(R.string.pasted));
            return true;
        case DELETE_WORD: // Undo: forget the item.
            if (clipboardPosition < 0) {
                return false; // Deletes from the text.
            }
            clipboardHistory.remove(items.get(clipboardPosition));
            int left = items.size() - 1;
            // The next swipe down reads the item that took its place.
            clipboardPosition--;
            callback.onNotify(true, Earcons.Sound.DELETE);
            speak(context.getString(left == 0 ? R.string.clipboard_removed_last
                    : R.string.clipboard_removed));
            return true;
        default:
            return false;
        }
    }

    // In the spelling granularity TalkBack's typo correction gestures apply.
    // Returns false for gestures that keep their usual meaning.
    private boolean handleSpellingAction(Context context,
            TalkBackGesture.Action action) {
        switch (action) {
        case MOVE_CURSOR_BACKWARD:
            doSpellCheck(context, SpellChecker.Direction.LEFT, 0,
                    listener.getCursor());
            return true;
        case MOVE_CURSOR_FORWARD:
            doSpellCheck(context, SpellChecker.Direction.RIGHT, 0,
                    listener.getCursor());
            return true;
        case ADD_SPACE:
            nextSpellCheckSuggestion(context);
            return true;
        case DELETE_CHARACTER:
            previousSpellCheckSuggestion(context);
            return true;
        case ADD_NEWLINE: // Confirm the suggestion.
            spellingSuggestion = null;
            speak(context.getString(R.string.suggestion_confirmed));
            return true;
        case DELETE_WORD: // Undo the suggestion.
            if (spellingSuggestion != null && spellCheckerMatchesWord()) {
                spellingSuggestion.reset();
                handleSpellingSuggestion(context);
            } else {
                speak(context.getString(R.string.nothing_to_undo));
            }
            return true;
        default:
            return false;
        }
    }

    private void openMenu(final Context context) {
        if (callback.onShowMenu(createMenuModel(context),
                new KeyboardMenu.OnCloseListener() {
                    @Override
                    public void onClose(boolean performing) {
                        closeMenu(context, !performing);
                    }
                })) {
            return;
        }
        menuPosition = 0;
        speak(context.getString(R.string.menu_opened) + " "
                + getMenuLabel(context, MenuItem.values()[0]));
    }

    // The name of an item in the spoken menu.
    private String getMenuLabel(Context context, MenuItem item) {
        if (item == MenuItem.TUTORIAL && tutorial != null) {
            return context.getString(R.string.menu_stop_tutorial);
        }
        if (item == MenuItem.EMOJI && emojiOpen) {
            return context.getString(R.string.menu_close_emoji);
        }
        return context.getString(item.resource);
    }

    // The menu as shown on screen.
    private KeyboardMenu.Model createMenuModel(final Context context) {
        return new KeyboardMenu.Model() {
            @Override
            public int getCount() {
                return MenuItem.values().length;
            }

            @Override
            public String getTitle(int item) {
                MenuItem menuItem = MenuItem.values()[item];
                return menuItem.setting != 0 ? context
                        .getString(menuItem.setting) : getMenuLabel(context,
                        menuItem);
            }

            @Override
            public String[] getValues(int item) {
                return getMenuValues(context, MenuItem.values()[item]);
            }

            @Override
            public int getValue(int item) {
                return getMenuValue(context, MenuItem.values()[item]);
            }

            @Override
            public String setValue(int item, int value) {
                return setMenuValue(context, MenuItem.values()[item], value);
            }

            @Override
            public void perform(int item) {
                performMenuItem(context, MenuItem.values()[item]);
            }
        };
    }

    // The values of a setting in the menu, or null if the item isn't one.
    private String[] getMenuValues(Context context, MenuItem item) {
        switch (item) {
        case SWITCH_GRADE:
            return new String[] { context.getString(R.string.grade_literary),
                    context.getString(R.string.grade_computer) };
        case SWITCH_TABLE:
            List<String> tables = listener.getTableNames();
            return tables.toArray(new String[tables.size()]);
        case KEYBOARD_ECHO:
            return getOptionNames(context, KeyboardEcho.values());
        case KEYBOARD_FEEDBACK:
            return getOptionNames(context, KeyboardFeedback.values());
        case AUTO_CAPS:
        case AUTO_CORRECT:
        case SPEAK_PASSWORDS:
        case PRIVACY:
        case GESTURE_PRACTICE:
            return new String[] { context.getString(R.string.menu_value_off),
                    context.getString(R.string.menu_value_on) };
        default:
            return null;
        }
    }

    private static String[] getOptionNames(Context context,
            Options.OptionList[] options) {
        String[] names = new String[options.length];
        for (int i = 0; i < options.length; i++) {
            names[i] = context.getString(options[i].getResource());
        }
        return names;
    }

    // The position of a setting's value in getMenuValues().
    private int getMenuValue(Context context, MenuItem item) {
        switch (item) {
        case SWITCH_GRADE:
            return listener.getDots() == 8 ? 1 : 0;
        case SWITCH_TABLE:
            return listener.getTableIndex();
        case KEYBOARD_ECHO:
            return KeyboardEcho.valueOf(
                    Integer.parseInt(Options.getStringPreference(context,
                            R.string.pref_echo_feedback_key,
                            KeyboardEcho.CHARACTER.getValue()))).ordinal();
        case KEYBOARD_FEEDBACK:
            return KeyboardFeedback.valueOf(
                    Integer.parseInt(Options.getStringPreference(context,
                            R.string.pref_keyboard_feedback_key,
                            KeyboardFeedback.ALL.getValue()))).ordinal();
        default:
            return Options.getBooleanPreference(context,
                    getMenuPreference(item), Boolean.parseBoolean(context
                            .getString(getMenuDefault(item)))) ? 1 : 0;
        }
    }

    // Changes a setting in the menu. Returns a message for the user, or null
    // to say the new value.
    private String setMenuValue(Context context, MenuItem item, int value) {
        switch (item) {
        case SWITCH_GRADE:
            if (getMenuValue(context, item) != value) {
                listener.switchBrailleType();
                callback.onSetLocale(listener.getLocale());
            }
            return null;
        case SWITCH_TABLE:
            String table = listener.selectTable(value);
            callback.onSetLocale(listener.getLocale());
            return table == null ? context.getString(R.string.no_braille_table)
                    : null;
        case KEYBOARD_ECHO:
            Options.writeStringPreference(context,
                    R.string.pref_echo_feedback_key,
                    KeyboardEcho.values()[value].getValue());
            return null;
        case KEYBOARD_FEEDBACK:
            Options.writeStringPreference(context,
                    R.string.pref_keyboard_feedback_key,
                    KeyboardFeedback.values()[value].getValue());
            return null;
        default:
            Options.writeBooleanPreference(context, getMenuPreference(item),
                    value == 1);
            if (item == MenuItem.PRIVACY) {
                callback.onPrivacy();
            } else if (item == MenuItem.AUTO_CORRECT && value == 1) {
                return getAutoCorrectWarning(context);
            }
            return null;
        }
    }

    // The preference of a menu item that turns something on or off.
    private static int getMenuPreference(MenuItem item) {
        switch (item) {
        case AUTO_CAPS:
            return R.string.pref_auto_caps_key;
        case AUTO_CORRECT:
            return R.string.pref_auto_correct_key;
        case SPEAK_PASSWORDS:
            return R.string.pref_echo_passwords_key;
        case PRIVACY:
            return R.string.pref_privacy_key;
        default:
            return R.string.pref_gesture_practice_key;
        }
    }

    private static int getMenuDefault(MenuItem item) {
        switch (item) {
        case AUTO_CAPS:
            return R.string.pref_auto_caps_default;
        case AUTO_CORRECT:
            return R.string.pref_auto_correct_default;
        case SPEAK_PASSWORDS:
            return R.string.pref_echo_passwords_default;
        case PRIVACY:
            return R.string.pref_privacy_default;
        default:
            return R.string.pref_gesture_practice_default;
        }
    }

    // Why auto-correct that was just turned on won't correct anything, or
    // null if it will.
    private String getAutoCorrectWarning(Context context) {
        autoCorrect.setLocale(listener.getLocale());
        if (autoCorrect.isAvailable()) {
            return null;
        }
        Locale language = autoCorrect.getLocale();
        if (language == null) {
            return context.getString(R.string.auto_correct_unavailable);
        }
        return String.format(context
                .getString(R.string.auto_correct_unavailable_language),
                language.getDisplayLanguage());
    }

    private void closeMenu(Context context, boolean announce) {
        menuPosition = -1;
        if (announce) {
            callback.onNotify(true, Earcons.Sound.MENU_CLOSE);
            speak(context.getString(R.string.menu_closed));
        }
    }

    // While the menu is open swipe up and down to move, right to choose and
    // left (or any gesture that closes things in TalkBack) to close.
    private void handleMenuAction(Context context, TalkBackGesture.Action action) {
        MenuItem[] items = MenuItem.values();
        switch (action) {
        case MOVE_CURSOR_BACKWARD:
            menuPosition = (menuPosition - 1 + items.length) % items.length;
            callback.onNotify(true, Earcons.Sound.MOVE);
            speak(getMenuLabel(context, items[menuPosition]));
            break;
        case MOVE_CURSOR_FORWARD:
            menuPosition = (menuPosition + 1) % items.length;
            callback.onNotify(true, Earcons.Sound.MOVE);
            speak(getMenuLabel(context, items[menuPosition]));
            break;
        case ADD_SPACE:
            MenuItem item = items[menuPosition];
            closeMenu(context, false);
            performMenuItem(context, item);
            break;
        case DELETE_CHARACTER:
        case HIDE_KEYBOARD:
        case HELP_AND_OTHER_ACTIONS:
            closeMenu(context, true);
            break;
        default:
            speak(context.getString(R.string.menu_instructions));
        }
    }

    private void performMenuItem(Context context, MenuItem item) {
        if (item.swipe != null) {
            // Done even while practising gestures or in the tutorial.
            performSwipe(context, item.swipe, false);
            return;
        }
        switch (item) {
        case VOICE_INPUT:
            doVoiceInput(context, true);
            break;
        case EMOJI:
            toggleEmoji(context);
            break;
        case AUTO_CORRECT:
            boolean correct = Options.switchBooleanPreference(context,
                    R.string.pref_auto_correct_key, Boolean.parseBoolean(context
                            .getString(R.string.pref_auto_correct_default)));
            String warning = correct ? getAutoCorrectWarning(context) : null;
            if (warning != null) {
                speak(warning);
            } else {
                speak(context.getString(correct ? R.string.auto_correct_enabled
                        : R.string.auto_correct_disabled));
            }
            break;
        case GESTURE_PRACTICE:
            boolean practice = Options.switchBooleanPreference(context,
                    R.string.pref_gesture_practice_key, Boolean
                            .parseBoolean(context
                                    .getString(R.string.pref_gesture_practice_default)));
            speak(context.getString(practice ? R.string.gesture_practice_enabled
                    : R.string.gesture_practice_disabled));
            break;
        case TUTORIAL:
            if (tutorial != null) {
                tutorial = null;
                speak(context.getString(R.string.tutorial_stopped));
            } else {
                startTutorial(context);
            }
            break;
        case SETTINGS:
            callback.onSetLocale(Locale.getDefault());
            Intent settings = new Intent(context, PreferenceIME.class);
            settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(settings);
            break;
        case HELP:
            callback.onSetLocale(Locale.getDefault());
            context.startActivity(ManualActivity.createIntent(context,
                    ManualActivity.SECTION_TALKBACK_GESTURES).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK));
            break;
        default:
        }
    }

    // Handle prompting user to confirm an action with a double swipe.
    private boolean isConfirmed(Context context, boolean fastDoubleTouch) {
        if (!fastDoubleTouch) {
            callback.onText("%s", context.getString(R.string.swipe_confirm),
                    false);
            return false;
        }
        return true;
    }

    // Perform the currently selected Edit Action on the region.
    private void selectAction(Context context) {
        switch (editAction) {
        case COPY:
            performContextMenuAction(context, true, android.R.id.copy,
                    R.string.copied, R.string.copy_error);
            listener.deselect();
            break;
        case CUT:
            if (performContextMenuAction(context, true, android.R.id.cut,
                    android.R.string.cut, R.string.cut_error)) {
                listener.setCursorToStartOfSelection();
            }
            break;
        case PASTE:
            if (performContextMenuAction(context, false, android.R.id.paste,
                    R.string.pasted, R.string.paste_error)) {
                int cursor = listener.getCursor();
                listener.setSelection(cursor);
            }
            break;
        case SPEAK:
        case DELETE:
            performAction(context, editAction);
            break;
        case SELECT_ALL:
            listener.selectAll();
            callback.onText("%s", context.getString(R.string.selected_all),
                    false);
            break;
        default:
        }
    }

    // Handle these actions by using the inbuilt android context menu action
    private boolean performContextMenuAction(Context context,
            boolean requiresSelection, int code, int successString,
            int errorString) {
        if (!requiresSelection || listener.setSelection()) {
            if (listener.performContextMenuAction(code)) {
                callback.onText("%s", context.getString(successString), false);
                return true;
            } else {
                callback.onText("%s", context.getString(errorString), false);
                return false;
            }
        } else {
            callback.onText("%s", context.getString(R.string.mark_not_set),
                    false);
            return false;
        }
    }

    // These actions aren't implemented by Android so do them ourselves.
    private boolean performAction(Context context, EditAction action) {
        if (listener.setSelection()) {
            CharSequence text = listener.getSelectedText(0);
            listener.deselect();
            switch (action) {
            case SPEAK:
                callback.onText(
                        "%s",
                        text == null ? context.getString(R.string.blank) : text
                                .toString(), listener.isPasswordField());
                break;
            case DELETE:
                if (listener.deleteSelection() && text != null) {
                    callback.onText(context.getString(R.string.deleted),
                            text.toString(), listener.isPasswordField());
                } else {
                    callback.onText("%s",
                            context.getString(R.string.nothing_to_delete),
                            false);
                }
                break;
            default:
                return false;
            }
            return true;
        }
        callback.onText("%s", context.getString(R.string.mark_not_set), false);
        return false;
    }

    private void nextAction(Context context) {
        editAction = editAction.next(clipboard);
        callback.onText("%s", context.getString(editAction.resource), false);
    }

    // Move the cursor left by the appropriate granularity and speak the result.
    private void moveLeft(Context context, Granularity granularity) {
        EditingUtilities.Word word = null;
        listener.finishComposingText();
        if (listener.isSelectAll()) {
            granularity = Granularity.ALL;
            listener.setSelection(0);
        }
        switch (granularity) {
        case CHARACTER:
            word = EditingUtilities.moveToPreviousCharacter(listener);
            break;
        case WORD:
            word = EditingUtilities.moveToPreviousWord(listener);
            break;
        case LINE:
            word = EditingUtilities.moveToPreviousLine(listener);
            break;
        case ALL:
            word = EditingUtilities.moveToHome(listener);
            break;
        default:
        }

        focusCursor = listener.getCursor();
        if (word != null) {
            callback.onText("%s",
                    !word.moveLeft ? context.getString(R.string.start_of_text)
                            : word.word,
                    word.moveLeft && listener.isPasswordField());
        }
    }

    // Move the cursor right by the appropriate granularity and speak the
    // result.
    private void moveRight(Context context, Granularity granularity) {
        EditingUtilities.Word word = null;
        listener.finishComposingText();
        if (listener.isSelectAll()) {
            granularity = Granularity.ALL;
            listener.setSelection(0);
        }
        switch (granularity) {
        case CHARACTER:
            word = EditingUtilities.moveToNextCharacter(listener);
            break;
        case WORD:
            word = EditingUtilities.moveToNextWord(listener);
            break;
        case LINE:
            word = EditingUtilities.moveToNextLine(listener);
            break;
        case ALL:
            word = EditingUtilities.moveToEnd(listener);
            break;
        default:
        }

        focusCursor = listener.getCursor();
        if (word != null) {
            callback.onText("%s",
                    !word.moveRight ? context.getString(R.string.end_of_text)
                            : word.word,
                    word.moveRight && listener.isPasswordField());
        }
    }

    // Perform backspace by the specified Granularity.
    private boolean backspace(Context context, Granularity granularity,
            boolean fastDoubleTouch) {
        EditingUtilities.Word word = null;
        boolean canDelete = true;
        if (granularity == Granularity.CHARACTER) {
            // A contracted word still being typed isn't in the text yet.
            String cell = listener.deleteHeldCell();
            if (cell != null) {
                if (cell.trim().length() > 0) {
                    callback.onText(context.getString(R.string.deleted), cell,
                            listener.isPasswordField());
                } else {
                    speak(context.getString(R.string.cell_deleted));
                }
                return true;
            }
        }
        if ((granularity == Granularity.CHARACTER
                || granularity == Granularity.WORD)
                && deleteSelectedText(context)) {
            focusCursor = -1;
            return true;
        }
        // After moving or reading, the character that was spoken is deleted
        // too, as if the cursor were after it, but never the text after it.
        boolean focused = focusCursor != -1
                && focusCursor == listener.getCursor();
        focusCursor = -1;
        switch (granularity) {
        case CHARACTER:
            if (focused) {
                listener.finishComposingText();
                word = EditingUtilities.getFocusedCharacter(listener);
                if (word != null) {
                    correctedFrom = null;
                    break;
                }
            }
            if (undoAutoCorrection(context)) {
                return true;
            }
            listener.finishComposingText();
            word = EditingUtilities.moveToPreviousCharacter(listener);
            break;
        case WORD:
            listener.finishComposingText();
            word = EditingUtilities.getWordToDelete(listener, focused);
            break;
        case LINE:
            canDelete = isConfirmed(context, fastDoubleTouch);
            if (canDelete) {
                listener.finishComposingText();
                int cursor = listener.getCursor();
                word = EditingUtilities.getLine(listener);
                if (word != null && (cursor > 0 || word.charsAfter > 0)) {
                    int moveChars = (cursor - word.charsBefore) > 0 ? 1 : 0;
                    listener.setSelection(cursor - moveChars - word.charsBefore);
                    word.charsBefore = word.charsBefore + moveChars
                            + word.charsAfter;
                }
            }
            break;
        case ALL:
            canDelete = isConfirmed(context, fastDoubleTouch);
            if (canDelete) {
                listener.finishComposingText();
                word = EditingUtilities.moveToHome(listener);
                word.word = EditingUtilities.getAllText(listener);
                word.charsBefore = word.word.length();
            }
            break;
        default:
        }
        return performDelete(context, word, canDelete);
    }

    // Given the text to delete and a canDelete flag do the actual deletion.
    // Deletes the selected text, such as text selected with the TalkBack
    // gestures, as editors do. Returns false if nothing is selected.
    private boolean deleteSelectedText(Context context) {
        listener.finishComposingText();
        int[] range = listener.getSelectionRange();
        if (range == null || range[0] == range[1]) {
            return false;
        }
        int start = Math.min(range[0], range[1]);
        int end = Math.max(range[0], range[1]);
        String deleted = null;
        ExtractedText text = listener.getAllText();
        if (text != null && text.text != null) {
            int from = Math.max(0, start - text.startOffset);
            int to = Math.min(text.text.length(), end - text.startOffset);
            if (from < to) {
                deleted = text.text.subSequence(from, to).toString();
            }
        }
        correctedFrom = null;
        listener.setSelection(end);
        if (!listener.deleteSurroundingText(end - start, 0)) {
            return false;
        }
        if (deleted != null) {
            callback.onText(context.getString(R.string.deleted), deleted,
                    listener.isPasswordField());
        }
        return true;
    }

    private boolean performDelete(Context context, EditingUtilities.Word word,
            boolean canDelete) {
        if (canDelete && word != null) {
            if (word.charsBefore > 0 || word.charsAfter > 0) {
                // cursor moved back word.charsBefore positions, so delete that
                // many chars ahead of the cursor.
                if (listener.deleteSurroundingText(0, word.charsBefore)) {
                    if (word.word != null) {
                        callback.onText(context.getString(R.string.deleted),
                                word.word, listener.isPasswordField());
                    }
                    return true;
                } else {
                    return false;
                }
            } else {
                callback.onText("%s",
                        context.getString(R.string.nothing_to_delete), false);
                return true;
            }
        }
        return false;
    }

    // Insert a certain character like a ' ' or '\n'
    private void typeCharacter(Context context, int code, String charName) {
        listener.finishComposingText();
        String word = wordBeforeCursor();
        listener.onKey(code);
        announceTyped(context, word, charName);
        if (code == ' ' && isAutoCorrectOn(context)) {
            autoCorrectWord(context);
        } else {
            echoMisspelling(context);
        }
    }

    // Adds a line break, which unlike the enter key never submits the text.
    private void addNewline(Context context) {
        listener.finishComposingText();
        String word = wordBeforeCursor();
        if (!listener.insertNewline()) {
            speak(context.getString(R.string.single_line_field));
            return;
        }
        announceTyped(context, word, context.getString(R.string.newline));
        echoMisspelling(context);
    }

    // The part of the word before the cursor.
    private String wordBeforeCursor() {
        Word word = EditingUtilities.getWord(listener);
        return word == null ? null : word.word.substring(0, word.charsBefore);
    }

    // Echoes the word that a space or new line finished. Character echo
    // names the space or new line instead, as does word echo when there is
    // no word before it.
    private void announceTyped(Context context, String word, String charName) {
        boolean hasWord = word != null && word.trim().length() > 0;
        String message = hasWord ? echoWord(context, word) : null;
        if (message == null) {
            message = echoCharacter(context, charName);
        }
        if (message == null && !hasWord) {
            message = echoWord(context, charName);
        }
        if (message != null) {
            callback.onText("%s", message, listener.isPasswordField());
        }
    }

    private void echoMisspelling(Context context) {
        if (MisspellingFeedback.get(context) != MisspellingFeedback.NONE
                && spellChecker.isSpellCheckAvailable()) {
            doSpellCheck(context, SpellChecker.Direction.UNDER_CURSOR, 0,
                    listener.getCursor() - 2);
        }
    }

    private boolean isAutoCorrectOn(Context context) {
        if (!Options.getBooleanPreference(context,
                R.string.pref_auto_correct_key, Boolean.parseBoolean(context
                        .getString(R.string.pref_auto_correct_default)))) {
            return false;
        }
        autoCorrect.setLocale(listener.getLocale());
        return autoCorrect.isAvailable() && listener.allowsCorrections();
    }

    // Replaces the word before the space just typed with the spell checker's
    // correction, if it is misspelled.
    private void autoCorrectWord(final Context context) {
        correctedFrom = null;
        final String word = AutoCorrect.wordBeforeSpace(listener
                .getTextBeforeCursor(AutoCorrect.MAX_WORD_LENGTH + 2));
        if (word == null || keptWords.contains(word)) {
            return;
        }
        final int cursor = listener.getCursor();
        autoCorrect.check(word, new AutoCorrect.Listener() {
            @Override
            public void onChecked(String checked, String correction,
                    boolean misspelled) {
                if (correction == null) {
                    if (misspelled) {
                        announceMisspelled(context);
                    }
                    return;
                }
                // Only correct if nothing was typed since, which could be
                // part of a contracted braille word being composed.
                CharSequence before = listener.getTextBeforeCursor(word
                        .length() + 1);
                if (listener.getCursor() != cursor || before == null
                        || !before.toString().equals(word + " ")) {
                    return;
                }
                listener.deleteSurroundingText(word.length() + 1, 0);
                listener.commitText(correction + " ", 1);
                correctedFrom = word;
                correctedTo = correction;
                callback.onText(context.getString(R.string.auto_corrected),
                        correction, listener.isPasswordField(),
                        Speech.QUEUE_ADD);
            }
        });
    }

    private void announceMisspelled(Context context) {
        MisspellingFeedback feedback = MisspellingFeedback.get(context);
        callback.onAlert(feedback.includes(MisspellingFeedback.VIBRATE),
                feedback.includes(MisspellingFeedback.SOUND)
                        ? Earcons.Sound.MISSPELLED : null);
        if (feedback.includes(MisspellingFeedback.SPEECH)) {
            callback.onText("%s", context.getString(R.string.word_misspelled),
                    false, Speech.QUEUE_ADD);
        }
    }

    // Deleting the space right after an auto-correction puts back the word
    // as it was typed, and leaves that word alone from then on.
    private boolean undoAutoCorrection(Context context) {
        String from = correctedFrom;
        String to = correctedTo;
        correctedFrom = null;
        if (from == null) {
            return false;
        }
        listener.finishComposingText();
        CharSequence before = listener.getTextBeforeCursor(to.length() + 1);
        if (before == null || !before.toString().equals(to + " ")) {
            return false;
        }
        listener.deleteSurroundingText(to.length() + 1, 0);
        listener.commitText(from, 1);
        keptWords.add(from);
        callback.onText(context.getString(R.string.auto_correct_undone), from,
                listener.isPasswordField());
        return true;
    }

    // Special logic for double space to insert a period followed by a space.
    private boolean handleDoubleSpace(Context context) {
        if (Options.getBooleanPreference(context,
                R.string.pref_double_space_period_key,
                Boolean.parseBoolean(context
                        .getString(R.string.pref_double_space_period_default)))) {
            CharSequence text = listener.getTextBeforeCursor(2);
            if (text != null) {
                if (text.length() == 2
                        && Character.isWhitespace(text.charAt(1))
                        && Character.isLetterOrDigit(text.charAt(0))) {
                    listener.deleteSurroundingText(1, 0);
                    listener.onKey('.');
                    typeCharacter(context, ' ', " ");
                    return true;
                }
            }
        }
        return false;
    }

    // Return true if the same gesture was typed quickly in succession.
    private boolean fastDoubleSwipe(Swipe swipe, long threshold) {
        if ((lastTouchTime + threshold) > System.currentTimeMillis()
                && lastSwipe == swipe) {
            lastTouchTime = 0;
            return true;
        } else {
            lastSwipe = swipe;
            lastTouchTime = System.currentTimeMillis();
            return false;
        }
    }

    // Get a particular granularity of text from the IME.
    private String getInput(Granularity granularity) {
        String text = "";
        Word word;
        switch (granularity) {
        case CHARACTER:
            text = EditingUtilities.getCharacter(listener);
            break;
        case WORD:
            word = EditingUtilities.getWord(listener);
            text = word == null ? null : word.word;
            break;
        case LINE:
            word = EditingUtilities.getLine(listener);
            text = word == null ? null : word.word;
            break;
        case ALL:
            text = EditingUtilities.getAllText(listener);
            break;
        default:
        }
        return text;
    }

    // Handle voice input.
    public boolean doVoiceInput(final Context context, boolean fastDoubleSwipe) {
        // Check for the "dangerous permission" for Android 6 and higher.
        if (context.checkPermission(Manifest.permission.RECORD_AUDIO,
                Process.myPid(), Process.myUid()) != PackageManager.PERMISSION_GRANTED) {
            // Fast double swipe to show the permission dialog so we don't
            // surprise the user having no screen reader or talking keyboard in
            // focus.
            if (!fastDoubleSwipe) {
                callback.onText("%s",
                        context.getString(R.string.voice_input_enable), false);
            } else { // Show permission dialog
                Intent intent = new Intent(context, IntentActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                intent.setAction(context
                        .getString(R.string.action_record_audio_permission));
                intent.putExtra(
                        context.getString(R.string.require_record_audio_now),
                        true);
                context.startActivity(intent);
            }
            return false; // We didn't do voice input.
        }

        VoiceInput.TextReadyListener textReadyListener = new VoiceInput.TextReadyListener() {

            @Override
            public void onTextReady(String text) {
                // Write the text and send it back to the callback.
                if (text != null && text.length() > 0) {
                    CharSequence before = listener.getTextBeforeCursor(1);
                    if (before != null && before.length() > 0
                            && !Character.isWhitespace(before.charAt(0))) {
                        listener.onKey(' ');
                    }
                    listener.commitText(text, 1);
                    callback.onText("%s", text, listener.isPasswordField());
                }
            }

            @Override
            public void onError(int error) {
                callback.onText("%s", String.format(
                        context.getString(R.string.voice_input_error), error),
                        false);
            }
        };

        if (voiceInput.start(context, textReadyListener)) {
            callback.onShutup();
        } else {
            callback.onText("%s",
                    context.getString(R.string.voice_input_is_not_available),
                    false);
            return false;
        }
        return true;
    }

    // Rules for echoing character. Return the character if it should be echoed
    // else null.
    private static String echoCharacter(Context context, String character) {
        if ((Integer.parseInt(Options.getStringPreference(context,
                R.string.pref_echo_feedback_key,
                KeyboardEcho.CHARACTER.getValue())) & KeyboardEcho.CHARACTER.value) != 0) {
            return character;
        }
        return null;
    }

    // Rules for echoing word. Return the word if it should be echoed
    // else null.
    private static String echoWord(Context context, String word) {
        if ((Integer.parseInt(Options.getStringPreference(context,
                R.string.pref_echo_feedback_key,
                KeyboardEcho.CHARACTER.getValue())) & KeyboardEcho.WORD.value) != 0) {
            return word;
        }
        return null;
    }

    // Some swipe actions should resolve to the same thing eg. dots 4 and 5
    // swipe right.
    private static Swipe normaliseSwipe(Swipe swipe) {
        if (swipe == Swipe.FIVE_RIGHT) {
            return Swipe.FOUR_RIGHT;
        }
        return swipe;
    }

    private void doSpellCheck(final Context context,
            SpellChecker.Direction direction, int move, int cursor) {
        SpellingSuggestionsReadyListener spellingListener = new SpellingSuggestionsReadyListener() {

            @Override
            public void suggestionsReady(Suggestion result) {
                spellingSuggestion = result;
                if (result != null
                        || spellingDirection == SpellChecker.Direction.UNDER_CURSOR) {
                    handleSpellingSuggestion(context);
                } else {
                    callback.onText("%s",
                            context.getString(R.string.no_more_misspellings),
                            false);
                }
            }
        };

        // Checked in the language of the braille table, like auto-correct.
        spellChecker.setLocale(listener.getLocale());
        String text = getInput(Granularity.ALL);
        spellingDirection = direction;
        directionThroughSuggestionList = move;
        if (text != null && text.length() > 0) {
            if (!spellChecker.checkSpelling(spellingListener, text, cursor,
                    direction)) {
                callback.onText("%s",
                        context.getString(R.string.spellcheck_not_supported),
                        false);
            }
        } else {
            callback.onText("%s", context.getString(R.string.blank), false);
        }
    }

    private void handleSpellingSuggestion(Context context) {
        boolean password = false;
        String message = null;

        if (spellingSuggestion == null && directionThroughSuggestionList != 0) {
            message = context.getString(R.string.word_correct);
        } else if (spellingSuggestion != null
                && spellingDirection == SpellChecker.Direction.UNDER_CURSOR) {
            spellingDirection = null;
            if (directionThroughSuggestionList > 0) {
                nextSpellCheckSuggestion(context);
            } else if (directionThroughSuggestionList < 0) {
                previousSpellCheckSuggestion(context);
            } else {
                announceMisspelled(context);
            }
        } else if (spellingSuggestion != null) {
            password = true;
            message = spellingSuggestion.isMisspelledWord() ? String.format(
                    context.getString(R.string.word_correction_misspelled),
                    spellingSuggestion.getCurrent()) : spellingSuggestion
                    .getCurrent();
            listener.setSelection(spellingSuggestion.offset);
            listener.deleteSurroundingText(0, spellingSuggestion.getLength());
            listener.commitText(spellingSuggestion.getCurrent(), 1);
            listener.setSelection(spellingSuggestion.offset);
            spellingSuggestion.setLength();
        }

        if (message != null) {
            callback.onText("%s", message, listener.isPasswordField()
                    && password, Speech.QUEUE_ADD);
        }
    }

    private void nextSpellCheckSuggestion(Context context) {
        if (spellingSuggestion != null) {
            if (spellCheckerMatchesWord()) {
                spellingSuggestion.next();
                handleSpellingSuggestion(context);
                return;
            }
        }
        doSpellCheck(context, SpellChecker.Direction.UNDER_CURSOR, 1,
                listener.getCursor());
    }

    private void previousSpellCheckSuggestion(Context context) {
        if (spellingSuggestion != null) {
            if (spellCheckerMatchesWord()) {
                spellingSuggestion.prev();
                handleSpellingSuggestion(context);
                return;
            }
        }
        doSpellCheck(context, SpellChecker.Direction.UNDER_CURSOR, -1,
                listener.getCursor());
    }

    private boolean spellCheckerMatchesWord() {
        String text = getInput(Granularity.ALL);
        if (text != null && spellingSuggestion != null) {
            int offset = spellingSuggestion.offset;
            int length = spellingSuggestion.getLength();
            int cursor = listener.getCursor();
            if (text.length() > 0 && (offset + length) <= text.length()
                    && cursor >= offset && cursor < (offset + length)) {
                return text.substring(offset, offset + length).equals(
                        spellingSuggestion.getCurrent());
            }
        }
        return false;
    }
}
