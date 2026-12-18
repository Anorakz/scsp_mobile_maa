package dev.scsp.subtitles;

import android.content.Context;
import org.json.*;
import java.io.*;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.*;

/** Resolves translated UI templates using the values already rendered by the game. */
final class TemplateLookup {
    private static final Pattern SLOT = Pattern.compile("\\{(\\d+)(?::[^{}]+)?\\}");
    private static final Pattern DATE_TIME = Pattern.compile(
            "(?:(\\d{4})/)?(\\d{1,2})/(\\d{1,2})((?:[01]\\d|2[0-3]):[0-5]\\d)");
    private static final Pattern DATE_LIKE_SUFFIX = Pattern.compile(
            "(?<![\\d/])(?=[\\d/]*[/])[\\d/]{3,12}\\d{2}:\\d{2}$");
    private static final Pattern DURATION = Pattern.compile("(?:あと)?\\{0\\}(?:日|時間|分|秒)");
    private static final Pattern COUNT = Pattern.compile("(?:\\d+|\\d{1,3}(?:,\\d{3})+)");
    private final Map<String, List<Template>> byAnchor = new HashMap<>();

    TemplateLookup(Context context) throws IOException, JSONException {
        try (InputStream in = context.getAssets().open("templates.json");
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
            StringBuilder data = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = reader.read(buf)) != -1) data.append(buf, 0, n);
            JSONArray rows = new JSONArray(data.toString());
            for (int i = 0; i < rows.length(); i++) {
                JSONArray row = rows.getJSONArray(i);
                Template t = new Template(row.getString(0), row.getString(1));
                if (!t.anchor.isEmpty()) byAnchor.computeIfAbsent(t.anchor, k -> new ArrayList<>()).add(t);
            }
        }
    }

    String lookup(String raw) {
        String text = normalize(raw);
        if (text.length() > 256) return "";
        String match = lookupNormalized(text);
        if (!match.isEmpty() || !text.contains("をー括ダウンロード")) return match;

        // The font can make the kanji 一 look like the katakana length mark.
        return lookupNormalized(text.replace("をー括ダウンロード", "を一括ダウンロード"));
    }

    private String lookupNormalized(String text) {
        int priority = -1;
        String best = "";
        Set<Template> seen = new HashSet<>();
        for (int i = 0; i < text.length(); i++) {
            for (int len = 1; len <= 4 && i + len <= text.length(); len++) {
                List<Template> candidates = byAnchor.get(text.substring(i, i + len));
                if (candidates == null) continue;
                for (Template t : candidates) {
                    if (t.fixedChars < priority || !seen.add(t)) continue;
                    String match = t.fill(text);
                    if (match.isEmpty()) continue;
                    if (t.fixedChars > priority) { best = match; priority = t.fixedChars; }
                    else if (!best.equals(match)) best = "";
                }
            }
        }
        return best;
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("\\s+", "");
    }

    static boolean malformedDeadline(String raw) {
        String value = deadlineValue(raw);
        return DATE_LIKE_SUFFIX.matcher(value).find() && formatDateTime(value).isEmpty();
    }

    static boolean validDeadline(String raw) {
        return !formatDateTime(deadlineValue(raw)).isEmpty();
    }

    private static String deadlineValue(String raw) {
        return raw.endsWith("まで") ? normalize(raw.substring(0, raw.length() - "まで".length())) : "";
    }

    private static String formatDateTime(String value) {
        Matcher match = DATE_TIME.matcher(value);
        if (!match.matches()) return "";
        String year = match.group(1);
        try {
            LocalDate.of(year == null ? 2000 : Integer.parseInt(year), Integer.parseInt(match.group(2)),
                    Integer.parseInt(match.group(3)));
        } catch (DateTimeException badDate) {
            return "";
        }
        return value.substring(0, match.start(4)) + " " + match.group(4);
    }

    private static final class Template {
        final String output;
        final List<String> ids = new ArrayList<>();
        final String regex;
        final String anchor;
        final int fixedChars;
        final boolean deadline;
        final boolean duration;
        Pattern pattern;

        Template(String jp, String zh) {
            String source = normalize(jp);
            deadline = source.equals("{0}まで");
            duration = DURATION.matcher(source).matches();
            Matcher m = SLOT.matcher(source);
            StringBuilder re = new StringBuilder();
            int start = 0, weight = 0;
            String longest = "";
            while (m.find()) {
                String literal = source.substring(start, m.start());
                if (literal.length() > longest.length()) longest = literal;
                weight += literal.length();
                // Adjacent slots have no observable boundary in the rendered text.
                if (literal.isEmpty() && !ids.isEmpty()) { longest = ""; weight = 0; break; }
                re.append(Pattern.quote(literal)).append("(.{1,96}?)");
                ids.add(m.group(1));
                start = m.end();
            }
            String tail = source.substring(start);
            if (SLOT.matcher(tail).find()) tail = "";
            if (tail.length() > longest.length()) longest = tail;
            regex = re.append(Pattern.quote(tail)).toString();
            fixedChars = weight + tail.length();
            anchor = longest.substring(0, Math.min(4, longest.length()));
            output = zh;
        }

        String fill(String text) {
            if (pattern == null) pattern = Pattern.compile(regex);
            Matcher m = pattern.matcher(text);
            if (!m.matches()) return "";
            Map<String, String> values = new HashMap<>();
            for (int i = 0; i < ids.size(); i++) {
                String value = m.group(i + 1);
                if (duration && !COUNT.matcher(value).matches()) return "";
                String prior = values.put(ids.get(i), value);
                if (prior != null && !prior.equals(value)) return "";
            }
            Matcher slots = SLOT.matcher(output);
            StringBuffer result = new StringBuffer();
            while (slots.find()) {
                String value = values.get(slots.group(1));
                if (value == null) return "";
                String dateTime = formatDateTime(value);
                if (!dateTime.isEmpty()) {
                    value = dateTime;
                } else if (deadline && DATE_LIKE_SUFFIX.matcher(value).find()) {
                    return "";
                }
                slots.appendReplacement(result, Matcher.quoteReplacement(value));
            }
            return slots.appendTail(result).toString();
        }
    }
}
