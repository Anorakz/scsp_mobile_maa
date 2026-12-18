package dev.scsp.subtitles;

import android.content.Context;
import android.content.res.AssetManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

final class Corpus implements AutoCloseable {
    private static final String ASSET = "corpus.sqlite3";
    static final int CANDIDATE_LIMIT = 64;
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern PUNCTUATION = Pattern.compile(
            "[「」『』()（）\\[\\]【】<>《》…‥・、,，.。!！?？~〜\\-—:：;；'\"“”‘’"
                    + "\\u2010-\\u2015\\u2212\\u2500-\\u257f\\uff0d\\u2043]");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\d+\\}");
    private static final Pattern TRANSLATION_SLOT = Pattern.compile("\\{\\d+(?::[^{}]+)?\\}");
    private static final String SMALL = "ァィゥェォッャュョヮヵヶヽヾぁぃぅぇぉっゃゅょゎゕゖゝゞ";
    private static final String LARGE = "アイウエオツヤユヨワカケルルあいうえおつやゆよわかけるる";
    private final SQLiteDatabase database;

    Corpus(Context context) throws IOException, JSONException {
        AssetManager assets = context.getAssets();
        String expected;
        try (InputStream manifest = assets.open("corpus_sources.json");
             ByteArrayOutputStream contents = new ByteArrayOutputStream()) {
            transfer(manifest, contents, null);
            expected = new JSONObject(new String(contents.toByteArray(), StandardCharsets.UTF_8))
                    .getString("databaseSha256");
        }
        if (!expected.matches("[0-9a-f]{64}")) {
            throw new IOException("Invalid Android corpus fingerprint");
        }
        File directory = context.getDir("corpus", Context.MODE_PRIVATE);
        File index = new File(directory, expected + ".sqlite3");
        if (!index.isFile()) {
            install(assets, index);
        }
        database = SQLiteDatabase.openDatabase(index.getPath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
        if (database.getVersion() != 2) {
            database.close();
            throw new IOException("Unsupported Android corpus schema");
        }
    }

    private static void install(AssetManager assets, File index) throws IOException {
        File temporary = File.createTempFile("corpus-", ".tmp", index.getParentFile());
        try {
            MessageDigest digest;
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IOException(e);
            }
            try (InputStream source = assets.open(ASSET);
                 FileOutputStream destination = new FileOutputStream(temporary)) {
                transfer(source, destination, digest);
            }
            StringBuilder hash = new StringBuilder(64);
            for (byte value : digest.digest()) {
                hash.append(Character.forDigit((value >>> 4) & 15, 16));
                hash.append(Character.forDigit(value & 15, 16));
            }
            if (!index.getName().equals(hash + ".sqlite3")) {
                throw new IOException("Android corpus fingerprint did not match the bundled index");
            }
            if (!temporary.renameTo(index) && !index.isFile()) {
                throw new IOException("Could not install the Android corpus index");
            }
        } finally {
            temporary.delete();
        }
    }

    private static void transfer(InputStream input, java.io.OutputStream output,
                                 MessageDigest digest) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
            if (digest != null) {
                digest.update(buffer, 0, read);
            }
        }
    }

    String lookupExact(String japanese) {
        String raw = normalizeRaw(japanese);
        String exact = value("SELECT text FROM exact WHERE key=?", raw);
        if (!exact.isEmpty()) {
            return display(exact);
        }
        String key = normalize(raw);
        return key.isEmpty() ? "" : display(value("SELECT text FROM normalized WHERE key=?", key));
    }

    String lookupFuzzy(String japanese) {
        return display(nearMatch(normalize(japanese)));
    }

    String lookupSpeaker(String japanese) {
        String key = normalize(japanese);
        return key.isEmpty() ? "" : display(value("SELECT text FROM speaker WHERE key=?", key));
    }

    static boolean hasPlaceholder(String text) {
        return TRANSLATION_SLOT.matcher(text).find();
    }

    private String value(String sql, String key) {
        try (Cursor result = database.rawQuery(sql, new String[]{key})) {
            return result.moveToFirst() ? result.getString(0) : "";
        }
    }

    private String nearMatch(String key) {
        int length = key.length();
        if (length < 8 || length > 120) {
            return "";
        }
        int maxDistance = length < 16 ? 1 : 2;
        String head = key.substring(0, 3);
        String tail = key.substring(length - 3);
        String min = Integer.toString(length - maxDistance);
        String max = Integer.toString(length + maxDistance);
        String size = " AND length(key) BETWEEN CAST(? AS INTEGER) AND CAST(? AS INTEGER)";
        String sql = "SELECT key,text FROM normalized WHERE key>=? AND key<?" + size + " UNION "
                + "SELECT key,text FROM normalized WHERE substr(key,-3)=?"
                + size + " LIMIT " + (CANDIDATE_LIMIT + 1);
        String bestText = "";
        int bestDistance = maxDistance + 1;
        boolean ambiguous = false;
        try (Cursor candidates = database.rawQuery(sql,
                new String[]{head, afterPrefix(head), min, max, tail, min, max})) {
            if (candidates.getCount() > CANDIDATE_LIMIT) {
                return "";
            }
            while (candidates.moveToNext()) {
                String target = candidates.getString(0);
                if (target.startsWith(key) || key.startsWith(target)) {
                    continue;
                }
                int distance = editDistance(key, target);
                String text = candidates.getString(1);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    bestText = text;
                    ambiguous = false;
                } else if (distance == bestDistance && !text.equals(bestText)) {
                    ambiguous = true;
                }
            }
        }
        return ambiguous ? "" : bestText;
    }

    List<Dialogue> dialogue(String first, String second, boolean multiline) {
        String sql = "SELECT chapter,ordinal,first,second,multiline,text FROM dialogue"
                + " WHERE first>=? AND first<? AND multiline=?";
        List<String> args = new ArrayList<>();
        args.add(first);
        args.add(afterPrefix(first));
        args.add(multiline ? "1" : "0");
        if (multiline) {
            sql += " AND second>=? AND second<?";
            args.add(second);
            args.add(afterPrefix(second));
        }
        return dialogQuery(sql + " LIMIT " + (CANDIDATE_LIMIT + 1), args.toArray(new String[0]));
    }

    List<Dialogue> chapter(String chapter) {
        return dialogQuery("SELECT chapter,ordinal,first,second,multiline,text FROM dialogue"
                + " WHERE chapter=? ORDER BY ordinal", new String[]{chapter});
    }

    private List<Dialogue> dialogQuery(String sql, String[] parameters) {
        List<Dialogue> rows = new ArrayList<>();
        try (Cursor cursor = database.rawQuery(sql, parameters)) {
            while (cursor.moveToNext()) {
                rows.add(new Dialogue(cursor.getString(0), cursor.getInt(1), cursor.getString(2),
                        cursor.getString(3), cursor.getInt(4) != 0, display(cursor.getString(5))));
            }
        }
        return rows;
    }

    static String dialogueKey(String text) {
        String normalized = normalize(text);
        StringBuilder key = new StringBuilder(normalized.length());
        normalized.codePoints().filter(Character::isLetterOrDigit).forEach(key::appendCodePoint);
        return key.toString();
    }

    private static String afterPrefix(String prefix) {
        int last = prefix.codePointBefore(prefix.length());
        return prefix.substring(0, prefix.length() - Character.charCount(last))
                + new String(Character.toChars(last + 1));
    }

    static String normalize(String text) {
        String key = normalizeRaw(text);
        key = WHITESPACE.matcher(key).replaceAll("");
        key = PUNCTUATION.matcher(key).replaceAll("");
        key = PLACEHOLDER.matcher(key).replaceAll("");
        StringBuilder kana = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            int index = SMALL.indexOf(c);
            kana.append(index < 0 ? c : LARGE.charAt(index));
        }
        return kana.toString();
    }

    private static String normalizeRaw(String text) {
        return Normalizer.normalize(text.replace("\r\n", "\n"), Normalizer.Form.NFKC).trim();
    }

    private static String display(String text) {
        return text.replace("\\r\\n", "\n").replace("\\n", "\n").trim();
    }

    private static int editDistance(String a, String b) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j < previous.length; j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                current[j] = Math.min(Math.min(previous[j] + 1, current[j - 1] + 1),
                        previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    @Override
    public void close() {
        database.close();
    }

    static final class Dialogue {
        final String chapter;
        final int ordinal;
        final String first;
        final String second;
        final boolean hasSecond;
        final String chinese;

        Dialogue(String chapter, int ordinal, String first, String second, boolean hasSecond, String chinese) {
            this.chapter = chapter;
            this.ordinal = ordinal;
            this.first = first;
            this.second = second;
            this.hasSecond = hasSecond;
            this.chinese = chinese;
        }
    }
}
