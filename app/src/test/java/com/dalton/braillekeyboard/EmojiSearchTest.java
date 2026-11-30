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
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.junit.Test;

public class EmojiSearchTest {
    // Reads the app's emoji assets; unit tests run in the app module.
    private final EmojiSearch search = new EmojiSearch(
            new EmojiSearch.Source() {
                @Override
                public InputStream open(String path) throws IOException {
                    return new FileInputStream(new File("src/main/assets",
                            path));
                }
            });

    @Test
    public void findsTheExactNameFirst() {
        List<EmojiSearch.Emoji> found = search.search(Locale.ENGLISH, "cat");
        assertEquals("cat", found.get(0).name);
    }

    @Test
    public void findsByTheStartOfAWord() {
        List<EmojiSearch.Emoji> found = search.search(Locale.ENGLISH, "smil");
        assertFalse(found.isEmpty());
        for (EmojiSearch.Emoji emoji : found.subList(0, 5)) {
            assertTrue(emoji.name, emoji.name.contains("smil"));
        }
    }

    @Test
    public void needsEveryWordOfTheQuery() {
        assertEquals("red heart",
                search.search(Locale.ENGLISH, "red hea").get(0).name);
        assertTrue(search.search(Locale.ENGLISH, "red zzz").isEmpty());
    }

    @Test
    public void listsEachEmojiOnce() {
        Set<String> seen = new HashSet<String>();
        for (EmojiSearch.Emoji emoji : search.search(Locale.ENGLISH, "face")) {
            assertTrue(emoji.emoji, seen.add(emoji.emoji));
        }
    }

    @Test
    public void ignoresCaseAndAccents() {
        assertEquals(search.search(Locale.ENGLISH, "cat").size(), search
                .search(Locale.ENGLISH, "CAT").size());
        assertFalse(search.search(Locale.FRENCH, "cafe").isEmpty());
    }

    @Test
    public void findsNothingForAnEmptyQuery() {
        assertTrue(search.search(Locale.ENGLISH, " ").isEmpty());
    }

    @Test
    public void fallsBackToEnglish() {
        assertEquals("cat",
                search.search(new Locale("xx"), "cat").get(0).name);
    }

    @Test
    public void splitsTheEmojiIntoGroups() throws IOException {
        int total = 0;
        for (int group = 0; group < EmojiSearch.GROUP_NAMES.length; group++) {
            List<EmojiSearch.Emoji> emoji = search.getGroup(Locale.ENGLISH,
                    group);
            assertFalse("group " + group, emoji.isEmpty());
            total += emoji.size();
        }
        assertEquals(countLines("src/main/assets/emoji/en.txt"), total);
        assertEquals("grinning face",
                search.getGroup(Locale.ENGLISH, 0).get(0).name);
        assertEquals("monkey face",
                search.getGroup(Locale.ENGLISH, 2).get(0).name);
        assertEquals("chequered flag",
                search.getGroup(Locale.ENGLISH, 8).get(0).name);
    }

    @Test
    public void everyLanguageHasEveryGroup() {
        String[] files = new File("src/main/assets/emoji").list();
        for (String file : files) {
            if (!file.endsWith(".txt")) {
                continue;
            }
            Locale locale = Locale.forLanguageTag(file.replace(".txt", ""));
            for (int group = 0; group < EmojiSearch.GROUP_NAMES.length;
                    group++) {
                assertFalse(file + " group " + group,
                        search.getGroup(locale, group).isEmpty());
            }
        }
    }

    private static int countLines(String path) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(path), "UTF-8"));
        try {
            int lines = 0;
            while (reader.readLine() != null) {
                lines++;
            }
            return lines;
        } finally {
            reader.close();
        }
    }

    @Test
    public void namesTheAssetOfALanguage() {
        assertEquals("he", EmojiSearch.assetName(new Locale("iw")));
        assertEquals("zh-Hant",
                EmojiSearch.assetName(new Locale("zh", "TW")));
        assertEquals("zh", EmojiSearch.assetName(new Locale("zh", "CN")));
        assertEquals("en", EmojiSearch.assetName(null));
    }
}
