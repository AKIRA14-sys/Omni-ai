package com.aicodingagent.app;

import android.graphics.Color;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class CodeSyntaxHighlighter {
    private static final int KEYWORD = Color.rgb(197, 146, 255);
    private static final int STRING = Color.rgb(152, 210, 156);
    private static final int COMMENT = Color.rgb(125, 145, 160);
    private static final int NUMBER = Color.rgb(245, 190, 120);
    private static final int TYPE = Color.rgb(100, 195, 235);

    private CodeSyntaxHighlighter() {}

    public static SpannableString highlight(String source, String language) {
        SpannableString out = new SpannableString(source == null ? "" : source);
        if (source == null || source.isEmpty()) return out;

        apply(out, Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|`(?:\\\\.|[^`\\\\])*`"), STRING);
        apply(out, Pattern.compile("//[^\\n]*|/\\*[\\s\\S]*?\\*/|#[^\\n]*"), COMMENT);
        apply(out, Pattern.compile("\\b\\d+(?:\\.\\d+)?\\b"), NUMBER);

        String lang = language == null ? "" : language.toLowerCase();
        String words = "class interface enum public private protected static final void int long float double boolean char byte new return if else for while do switch case break continue try catch finally throw throws import package extends implements this super null true false const let var function async await export default from as def lambda self None True False";
        if (lang.contains("python") || lang.equals("py")) {
            words = "def class return if elif else for while in import from as try except finally raise with lambda pass break continue and or not is None True False self async await";
        } else if (lang.contains("sql")) {
            words = "SELECT FROM WHERE INSERT INTO VALUES UPDATE SET DELETE CREATE TABLE ALTER DROP JOIN LEFT RIGHT INNER ON GROUP BY ORDER HAVING LIMIT AND OR NOT NULL PRIMARY KEY FOREIGN REFERENCES";
        } else if (lang.contains("html") || lang.contains("xml")) {
            words = "html head body div span script style class id href src";
        }
        apply(out, Pattern.compile("\\b(" + words.replace(" ", "|") + ")\\b", Pattern.CASE_INSENSITIVE), KEYWORD);
        apply(out, Pattern.compile("\\b[A-Z][A-Za-z0-9_]*\\b"), TYPE);
        return out;
    }

    private static void apply(SpannableString text, Pattern pattern, int color) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            text.setSpan(new ForegroundColorSpan(color), matcher.start(), matcher.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }
}
