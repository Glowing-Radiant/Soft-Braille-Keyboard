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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds newer releases of the app on GitHub, from the pages a browser would
 * use. GitHub's API only answers 60 requests an hour from one internet address,
 * which many phones can share, and some internet providers block its site for
 * raw files.
 *
 * The addresses must match what the release workflow publishes, see
 * RELEASING.md.
 */
final class Releases {
    private static final String REPOSITORY = "Glowing-Radiant/Soft-Braille-Keyboard";
    private static final String SITE = "https://github.com/" + REPOSITORY;
    private static final int TIMEOUT_MS = 15000;
    // Pre-releases, which have a suffix such as -beta1, don't match.
    private static final Pattern TAG = Pattern
            .compile("/releases/tag/v(\\d{1,9}(?:\\.\\d{1,9})*)(?=\"|$)");
    private static final Pattern CHECKSUM = Pattern
            .compile("^([0-9a-f]{64})\\b");
    private static final Pattern CONTENT = Pattern.compile(
            "<content[^>]*>(.*?)</content>", Pattern.DOTALL);
    private static final Pattern BLOCK = Pattern.compile(
            "<(h[1-6]|li|p)\\b[^>]*>(.*?)</\\1>", Pattern.DOTALL);
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");
    // GitHub's link to the changes in the code.
    private static final String CHANGELOG = "Full Changelog";

    /** What changed in one version. */
    static final class Notes {
        final String version;
        final List<Line> lines;

        Notes(String version, List<Line> lines) {
            this.version = version;
            this.lines = lines;
        }
    }

    /** A line of release notes without its markup. */
    static final class Line {
        enum Type {
            HEADING, BULLET, PARAGRAPH
        }

        final Type type;
        final String text;

        Line(Type type, String text) {
            this.type = type;
            this.text = text;
        }
    }

    private Releases() {
    }

    /** Asks GitHub for the version of the newest release. Blocks. */
    static String latestVersion() throws IOException {
        HttpURLConnection connection = connect(SITE + "/releases/latest");
        try {
            // It leads to the page of the release, .../releases/tag/v1.2.3.
            connection.setInstanceFollowRedirects(false);
            String page = connection.getHeaderField("Location");
            List<String> versions = findVersions(page == null ? "" : page);
            if (versions.isEmpty()) {
                throw new IOException("No release, HTTP "
                        + connection.getResponseCode());
            }
            return versions.get(0);
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Gets the notes of the versions after installed, up to latest, newest
     * first. Blocks.
     */
    static List<Notes> notesSince(String installed, String latest)
            throws IOException {
        return parseFeed(read(SITE + "/releases.atom"), installed, latest);
    }

    /** Starts downloading the APK of a version. The caller disconnects. */
    static HttpURLConnection openApk(String version) throws IOException {
        HttpURLConnection connection = connect(apkUrl(version));
        checkFound(connection);
        return connection;
    }

    /** Gets the SHA-256 of the APK of a version, in lower case hex. Blocks. */
    static String apkChecksum(String version) throws IOException {
        String checksum = parseChecksum(read(apkUrl(version) + ".sha256"));
        if (checksum == null) {
            throw new IOException("No checksum");
        }
        return checksum;
    }

    private static String apkUrl(String version) {
        return SITE + "/releases/download/v" + version
                + "/SoftBrailleKeyboard-" + version + ".apk";
    }

    /** Whether version, such as 3.10.0, is higher than other. */
    static boolean isNewer(String version, String other) {
        String[] a = version.split("-")[0].split("\\.");
        String[] b = other.split("-")[0].split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? Integer.parseInt(a[i]) : 0;
            int y = i < b.length ? Integer.parseInt(b[i]) : 0;
            if (x != y) {
                return x > y;
            }
        }
        return false;
    }

    /** The versions of the releases that text links to, in its order. */
    static List<String> findVersions(String text) {
        List<String> versions = new ArrayList<String>();
        Matcher matcher = TAG.matcher(text);
        while (matcher.find()) {
            if (!versions.contains(matcher.group(1))) {
                versions.add(matcher.group(1));
            }
        }
        return versions;
    }

    /** Reads the output of sha256sum, or returns null if it isn't that. */
    static String parseChecksum(String text) {
        Matcher matcher = CHECKSUM.matcher(text.trim().toLowerCase(
                Locale.ROOT));
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * Reads the notes of the versions after installed, up to latest, from the
     * feed of releases.
     */
    static List<Notes> parseFeed(String feed, String installed, String latest) {
        List<Notes> notes = new ArrayList<Notes>();
        String[] entries = feed.split("<entry>");
        // The feed itself comes before the first entry.
        for (int i = 1; i < entries.length; i++) {
            List<String> versions = findVersions(entries[i]);
            Matcher content = CONTENT.matcher(entries[i]);
            if (!versions.isEmpty() && content.find()
                    && isNewer(versions.get(0), installed)
                    && !isNewer(versions.get(0), latest)) {
                notes.add(new Notes(versions.get(0),
                        parseNotes(unescape(content.group(1)))));
            }
        }
        return notes;
    }

    // Reads the headings, list items and paragraphs of the HTML of the notes.
    private static List<Line> parseNotes(String html) {
        List<Line> lines = new ArrayList<Line>();
        Matcher matcher = BLOCK.matcher(html);
        while (matcher.find()) {
            String text = unescape(TAGS.matcher(matcher.group(2)).replaceAll(
                    "")).trim();
            if (text.length() == 0 || text.startsWith(CHANGELOG)) {
                continue;
            }
            Line.Type type = Line.Type.HEADING;
            if (matcher.group(1).equals("li")) {
                type = Line.Type.BULLET;
            } else if (matcher.group(1).equals("p")) {
                type = Line.Type.PARAGRAPH;
            }
            lines.add(new Line(type, text));
        }
        return lines;
    }

    private static String unescape(String text) {
        // The ampersand last, as it can be part of an escaped entity.
        return text.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&amp;", "&");
    }

    private static String read(String url) throws IOException {
        HttpURLConnection connection = connect(url);
        try {
            checkFound(connection);
            InputStream in = connection.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                out.write(buffer, 0, read);
            }
            return out.toString("UTF-8");
        } finally {
            connection.disconnect();
        }
    }

    private static void checkFound(HttpURLConnection connection)
            throws IOException {
        if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
            int code = connection.getResponseCode();
            connection.disconnect();
            throw new IOException("HTTP " + code);
        }
    }

    private static HttpURLConnection connect(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url)
                .openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        // The default tells the model of the phone.
        connection.setRequestProperty("User-Agent", "SoftBrailleKeyboard");
        return connection;
    }
}
