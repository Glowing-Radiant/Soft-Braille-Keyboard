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

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import com.dalton.braillekeyboard.Pad.Coords;

import org.junit.Test;

public class OverlappedSwipeTest {
    private static final int THRESHOLD = 50;

    private final OverlappedSwipe overlapped = new OverlappedSwipe();
    private final Coords[] fingers = new Coords[8];

    private Coords down(int id) {
        overlapped.onFingerDown(fingers, THRESHOLD);
        fingers[id] = new Coords(id, 100 * id, 100);
        return fingers[id];
    }

    private static void move(Coords finger, int x, int y) {
        finger.setSecondCords(finger.x + x, finger.y + y);
    }

    private Coords lift() {
        return overlapped.onFingerUp(fingers, THRESHOLD);
    }

    @Test
    public void swipeBeforeTheNextLetterStandsAlone() {
        Coords swipe = down(0);
        move(swipe, 60, 5);
        down(1);
        down(2);
        assertSame(swipe, lift());
        // The letter is left to be typed as usual.
        fingers[0] = null;
        assertNull(lift());
    }

    @Test
    public void nextLetterMayMoveLikeATap() {
        Coords swipe = down(0);
        move(swipe, 0, -60);
        move(down(1), 20, 10);
        assertSame(swipe, lift());
    }

    @Test
    public void swipeWithTwoFingersStaysTogether() {
        move(down(0), 60, 0);
        move(down(1), 60, 0);
        assertNull(lift());
    }

    @Test
    public void swipeWhileHoldingADotStaysTogether() {
        down(0);
        move(down(1), 60, 0);
        assertNull(lift());
    }

    @Test
    public void fingerDownBeforeTheSwipeStaysTogether() {
        Coords swipe = down(0);
        move(swipe, 40, 0);
        down(1);
        move(swipe, 60, 0);
        assertNull(lift());
    }

    @Test
    public void onlyTheFirstFingerToLiftDecides() {
        move(down(0), 60, 0);
        Coords second = down(1);
        move(second, 60, 0);
        assertNull(lift());
        move(second, 0, 0);
        assertNull(lift());
    }

    @Test
    public void oneSwipeOrLetterIsNotOverlapped() {
        Coords only = down(0);
        assertNull(lift());
        move(only, 60, 0);
        assertNull(lift());
    }

    @Test
    public void resetForgetsTheSwipe() {
        move(down(0), 60, 0);
        down(1);
        overlapped.reset();
        assertNull(lift());
    }
}
