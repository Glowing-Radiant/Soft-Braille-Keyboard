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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import com.dalton.braillekeyboard.Releases.Line;
import com.dalton.braillekeyboard.Releases.Notes;

import org.junit.Test;

public class ReleasesTest {

    @Test
    public void comparesVersionsByNumber() {
        assertTrue(Releases.isNewer("9.0.0", "8.0.0"));
        assertTrue(Releases.isNewer("10.0.0", "9.1.0"));
        assertTrue(Releases.isNewer("8.10.0", "8.9.0"));
        assertTrue(Releases.isNewer("8.0.1", "8.0"));
        assertFalse(Releases.isNewer("8.0.0", "8.0.0"));
        assertFalse(Releases.isNewer("8.0", "8.0.0"));
        assertFalse(Releases.isNewer("7.1.0", "8.0.0"));
        assertFalse(Releases.isNewer("8.0.0", "8.0.0-dev"));
    }

    @Test
    public void findsTheVersionOfAReleasePage() {
        assertEquals(Collections.singletonList("8.0.0"),
                Releases.findVersions("https://github.com/Glowing-Radiant/"
                        + "Soft-Braille-Keyboard/releases/tag/v8.0.0"));
        assertTrue(Releases.findVersions("https://github.com/login").isEmpty());
        assertTrue(Releases.findVersions("").isEmpty());
    }

    @Test
    public void leavesOutPreReleases() {
        assertEquals(Arrays.asList("9.0.0", "8.0.0"), Releases.findVersions(
                "<link href=\"https://github.com/a/b/releases/tag/v9.0.0\"/>"
                + "<link href=\"https://github.com/a/b/releases/tag/v9.0.0-beta1\"/>"
                + "<link href=\"https://github.com/a/b/releases/tag/v8.0.0\"/>"));
    }

    @Test
    public void readsChecksumFiles() {
        String sum = "9161a2743bb00e7855bd986c9e7d762d"
                + "1a4a6faf1db9ff8dc066c239bc677fd6";
        assertEquals(sum, Releases.parseChecksum(sum
                + "  SoftBrailleKeyboard-8.0.0.apk\n"));
        assertNull(Releases.parseChecksum("Not Found"));
        assertNull(Releases.parseChecksum(""));
    }

    @Test
    public void readsTheNotesOfNewerVersions() {
        String feed = "<feed>" + entry("9.1.0", "") + entry("9.0.0-beta1", "")
                + entry("9.0.0", "&lt;p&gt;Intro.&lt;/p&gt;\n"
                        + "&lt;h2&gt;New&lt;/h2&gt;\n&lt;ul&gt;\n&lt;li&gt;"
                        + "&lt;strong&gt;Emoji.&lt;/strong&gt; It&#39;s "
                        + "&lt;a href=&quot;x&quot;&gt;here&lt;/a&gt;, a &amp;lt; "
                        + "b &amp;amp; c.&lt;/li&gt;\n&lt;/ul&gt;\n&lt;p&gt;"
                        + "&lt;strong&gt;Full Changelog&lt;/strong&gt;: x"
                        + "&lt;/p&gt;")
                + entry("8.1.0", "") + entry("8.0.0", "") + "</feed>";
        List<Notes> notes = Releases.parseFeed(feed, "8.0.0", "9.0.0");
        assertEquals(2, notes.size());
        assertEquals("9.0.0", notes.get(0).version);
        assertEquals("8.1.0", notes.get(1).version);
        List<Line> lines = notes.get(0).lines;
        assertEquals(3, lines.size());
        assertEquals(Line.Type.PARAGRAPH, lines.get(0).type);
        assertEquals("Intro.", lines.get(0).text);
        assertEquals(Line.Type.HEADING, lines.get(1).type);
        assertEquals("New", lines.get(1).text);
        assertEquals(Line.Type.BULLET, lines.get(2).type);
        assertEquals("Emoji. It's here, a < b & c.", lines.get(2).text);
    }

    private static String entry(String version, String notes) {
        return "<entry><link rel=\"alternate\" href=\"https://github.com/a/b/"
                + "releases/tag/v" + version + "\"/><content type=\"html\">"
                + notes + "</content></entry>";
    }
}
