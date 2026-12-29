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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import android.content.Context;
import android.content.res.AssetManager;

/**
 * Finds emoji by their names and keywords, from the Unicode CLDR annotations
 * in assets/emoji (see scripts/update_emoji.py), in the language of the
 * braille table.
 *
 * Every word of the query has to start a word of the emoji's name or
 * keywords. Emoji whose name or a keyword is the query come first, then
 * those whose name or a keyword starts with it, each in the Unicode emoji
 * order, so the same emoji is never listed twice.
 *
 * The emoji can also be browsed by the groups of the Unicode emoji order,
 * such as smileys or animals.
 */
public final class EmojiSearch {
    private static final String DIRECTORY = "emoji/";
    private static final String FALLBACK = "en";
    // The number of ranks Emoji.rank() gives.
    private static final int RANKS = 5;
    // Compiled once, as they are used for each of thousands of keywords.
    private static final Pattern WORD_SEPARATOR = Pattern
            .compile("[^\\p{L}\\p{N}]+");
    private static final Pattern ACCENTS = Pattern.compile("\\p{Mn}+");

    /** The names of the groups, in the Unicode emoji order. */
    public static final int[] GROUP_NAMES = { R.string.emoji_group_smileys,
            R.string.emoji_group_people, R.string.emoji_group_animals,
            R.string.emoji_group_food, R.string.emoji_group_travel,
            R.string.emoji_group_activities, R.string.emoji_group_objects,
            R.string.emoji_group_symbols, R.string.emoji_group_flags };
    // The first emoji of each group: grinning face, waving hand, monkey
    // face, grapes, globe showing Europe-Africa, jack-o-lantern, glasses,
    // ATM sign and chequered flag. The Unicode component group, such as
    // skin tones, isn't in the emoji files.
    private static final int[] GROUP_STARTS = { 0x1F600, 0x1F44B, 0x1F435,
            0x1F347, 0x1F30D, 0x1F383, 0x1F453, 0x1F3E7, 0x1F3C1 };

    /** An emoji with its name in the language searched. */
    public static final class Emoji {
        public final String emoji;
        public final String name;
        // Normalised for matching.
        private final String key;
        private final String[] keywords;
        private final String[] words;

        Emoji(String emoji, String name, String[] keywords) {
            this.emoji = emoji;
            this.name = name;
            key = normalise(name);
            this.keywords = new String[keywords.length];
            List<String> words = new ArrayList<String>();
            addWords(words, key);
            for (int i = 0; i < keywords.length; i++) {
                this.keywords[i] = normalise(keywords[i]);
                words.add(this.keywords[i]);
                addWords(words, this.keywords[i]);
            }
            this.words = words.toArray(new String[words.size()]);
        }

        private static void addWords(List<String> words, String text) {
            for (String word : WORD_SEPARATOR.split(text)) {
                if (word.length() > 0) {
                    words.add(word);
                }
            }
        }

        // How well the emoji matches the query, lower is better, or -1.
        int rank(String query, String[] queryWords) {
            for (String queryWord : queryWords) {
                if (!startsAWord(queryWord)) {
                    return -1;
                }
            }
            if (key.equals(query)) {
                return 0;
            }
            for (String keyword : keywords) {
                if (keyword.equals(query)) {
                    return 1;
                }
            }
            if (key.startsWith(query)) {
                return 2;
            }
            for (String keyword : keywords) {
                if (keyword.startsWith(query)) {
                    return 3;
                }
            }
            return 4;
        }

        private boolean startsAWord(String prefix) {
            for (String word : words) {
                if (word.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Opens the emoji names of a language, such as emoji/en.txt. */
    interface Source {
        InputStream open(String path) throws IOException;
    }

    // Kept while the keyboard's process runs, as reading the emoji names is
    // too slow to do again for each text field.
    private static EmojiSearch instance;

    private final Source source;
    private String language;
    private List<Emoji> emoji = new ArrayList<Emoji>();

    /** The shared instance, which keeps the emoji names it has read. */
    public static EmojiSearch get(Context context) {
        if (instance == null) {
            instance = new EmojiSearch(context.getApplicationContext()
                    .getAssets());
        }
        return instance;
    }

    private EmojiSearch(final AssetManager assets) {
        this(new Source() {
            @Override
            public InputStream open(String path) throws IOException {
                return assets.open(path);
            }
        });
    }

    EmojiSearch(Source source) {
        this.source = source;
    }

    /**
     * Finds the emoji matching a query, best first.
     *
     * @param locale
     *            The language to search in, usually the braille table's.
     *            English is used for languages without emoji names.
     */
    public List<Emoji> search(Locale locale, String query) {
        load(assetName(locale));
        String normalised = normalise(query).trim();
        List<Emoji> results = new ArrayList<Emoji>();
        if (normalised.length() == 0) {
            return results;
        }
        String[] queryWords = normalised.split("\\s+");
        // One list per rank, each in the Unicode emoji order.
        List<List<Emoji>> ranked = new ArrayList<List<Emoji>>();
        for (int i = 0; i < RANKS; i++) {
            ranked.add(new ArrayList<Emoji>());
        }
        for (Emoji e : emoji) {
            int rank = e.rank(normalised, queryWords);
            if (rank >= 0) {
                ranked.get(rank).add(e);
            }
        }
        for (List<Emoji> list : ranked) {
            results.addAll(list);
        }
        return results;
    }

    /**
     * The emoji of a group, in the Unicode emoji order.
     *
     * @param group
     *            The group, an index into GROUP_NAMES.
     */
    public List<Emoji> getGroup(Locale locale, int group) {
        load(assetName(locale));
        int start = findGroup(group);
        int end = findGroup(group + 1);
        return new ArrayList<Emoji>(emoji.subList(start, Math.max(start,
                end)));
    }

    // Where a group starts. Should a language miss the group's first emoji,
    // its emoji stay in the group before.
    private int findGroup(int group) {
        if (group == 0) {
            return 0;
        }
        if (group == GROUP_STARTS.length) {
            return emoji.size();
        }
        String first = new String(Character.toChars(GROUP_STARTS[group]));
        for (int i = 0; i < emoji.size(); i++) {
            if (emoji.get(i).emoji.equals(first)) {
                return i;
            }
        }
        return findGroup(group + 1);
    }

    // The asset with the emoji names of a language, as the script names it.
    static String assetName(Locale locale) {
        if (locale == null) {
            return FALLBACK;
        }
        String language = locale.getLanguage();
        if ("iw".equals(language)) {
            return "he";
        }
        if ("no".equals(language)) {
            return "nb";
        }
        if ("zh".equals(language)
                && ("TW".equals(locale.getCountry())
                        || "HK".equals(locale.getCountry()) || "Hant"
                            .equals(locale.getScript()))) {
            return "zh-Hant";
        }
        return language.length() > 0 ? language : FALLBACK;
    }

    private void load(String name) {
        if (name.equals(language)) {
            return;
        }
        List<Emoji> loaded = read(name);
        if (loaded == null && !FALLBACK.equals(name)) {
            loaded = read(FALLBACK);
        }
        emoji = loaded != null ? loaded : new ArrayList<Emoji>();
        language = name;
    }

    private List<Emoji> read(String name) {
        InputStream in = null;
        try {
            in = source.open(DIRECTORY + name + ".txt");
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    in, "UTF-8"));
            List<Emoji> list = new ArrayList<Emoji>();
            String line;
            while ((line = reader.readLine()) != null) {
                String[] fields = line.split("\t");
                if (fields.length < 2) {
                    continue;
                }
                String[] keywords = fields.length > 2 ? fields[2]
                        .split("\\|") : new String[0];
                list.add(new Emoji(fields[0], fields[1], keywords));
            }
            return list;
        } catch (IOException e) {
            return null; // No emoji names in this language.
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException e) {
                    // Nothing more to do.
                }
            }
        }
    }

    // Lower case without accents, so "cafe" finds "café".
    private static String normalise(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (isAscii(lower)) {
            return lower;
        }
        return ACCENTS.matcher(Normalizer.normalize(lower,
                Normalizer.Form.NFD)).replaceAll("");
    }

    private static boolean isAscii(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 0x7F) {
                return false;
            }
        }
        return true;
    }
}
