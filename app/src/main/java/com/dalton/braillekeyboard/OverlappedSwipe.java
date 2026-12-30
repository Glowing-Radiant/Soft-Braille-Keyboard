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

import com.dalton.braillekeyboard.Pad.Coords;

/**
 * Finds a swipe whose finger is still down when the next letter or gesture
 * begins, as happens when typing fast. Without this the swipe and what follows
 * it look like one gesture that means nothing, and both are lost.
 *
 * The swipe stands on its own if its finger had already swiped before any
 * other finger went down, and the other fingers are still where they went down
 * when the first finger lifts. If they moved too, it is a swipe with several
 * fingers.
 */
final class OverlappedSwipe {
    // The finger that swiped before the others went down, if any.
    private Coords swipe;

    /**
     * Call before adding a finger that goes down.
     *
     * @param fingers
     *            The fingers of the gesture so far, with null for none.
     * @param threshold
     *            How far a finger has to move for a swipe.
     */
    void onFingerDown(Coords[] fingers, int threshold) {
        Coords only = null;
        for (Coords finger : fingers) {
            if (finger == null) {
                continue;
            }
            if (only != null) {
                return; // Not the second finger.
            }
            only = finger;
        }
        swipe = only != null && only.isSwipe(threshold) ? only : null;
    }

    /**
     * Call when a finger lifts, after updating where it is.
     *
     * @return The finger, one of fingers, whose swipe is complete and apart
     *         from the other fingers, or null.
     */
    Coords onFingerUp(Coords[] fingers, int threshold) {
        Coords result = swipe;
        // Only the first finger to lift can tell the swipe apart.
        swipe = null;
        if (result == null || !result.isSwipe(threshold)) {
            return null;
        }
        for (Coords finger : fingers) {
            if (finger != null && finger != result
                    && finger.isSwipe(threshold)) {
                return null;
            }
        }
        return result;
    }

    /** Call when a gesture ends. */
    void reset() {
        swipe = null;
    }
}
