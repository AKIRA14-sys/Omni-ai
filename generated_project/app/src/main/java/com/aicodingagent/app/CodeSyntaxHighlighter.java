
package com.aicodingagent.app;

import android.graphics.Color;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class CodeSyntaxHighlighter {
    private static final int KEYWORD =
        Color.rgb(197, 146, 255);
    private static final int STRING =
        Color.rgb(152, 210, 156);
    private static final int COMMENT =
        Color.rgb(125, 145, 160);
    private static final int NUMBER =
        Color.rgb(245, 190, 120);
    private static final int TYPE =
        Color.rgb(100, 195, 235);
    private static final int FUNCTION =
        Color.rgb(100, 195, 235);

    private CodeSyntaxHighlighter() {}

    public static SpannableString highlight(
        String source,
        String language
    ) {
        String code = source == null ? "" : source;
        SpannableString output = new SpannableString(code);

        if (code.isEmpty()) return output;

        String lang = language == null
            ? ""
            : language.toLowerCase(Locale.ROOT);

        // Strings: single quotes, double quotes and template strings.
        apply(
            output,
            Pattern.compile(
                "\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|`(?:\\\\.|[^`\\\\])*`"
            ),
            STRING
        );

        // Comments.
        if (lang.contains("python") || lang.equals("py")) {
            apply(
                output,
                Pattern.compile("#[^\\n]*"),
                COMMENT
            );
            apply(
                output,
                Pattern.compile(
                    "\"\"\"[\\s\\S]*?\"\"\"|'''[\\s\\S]*?'''"
                ),
                COMMENT
            );
        } else if (lang.contains("html") ||
                   lang.contains("xml")) {
            apply(
                output,
                Pattern.compile("<!--[\\s\\S]*?-->"),
                COMMENT
            );
        } else if (lang.contains("sql")) {
            apply(
                output,
                Pattern.compile("--[^\\n]*|/\\*[\\s\\S]*?\\*/"),
                COMMENT
            );
        } else {
            apply(
                output,
                Pattern.compile("//[^\\n]*|/\\*[\\s\\S]*?\\*/"),
                COMMENT
            );
        }

        // Numbers.
        apply(
            output,
            Pattern.compile(
                "\\b(?:0[xX][0-9a-fA-F]+|\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)\\b"
            ),
            NUMBER
        );

        String keywords = getKeywords(lang);

        if (!keywords.isEmpty()) {
            StringBuilder regex = new StringBuilder("\\b(");
            String[] words = keywords.split(" ");

            for (int i = 0; i < words.length; i++) {
                if (i > 0) regex.append("|");
                regex.append(Pattern.quote(words[i]));
            }

            regex.append(")\\b");

            apply(
                output,
                Pattern.compile(
                    regex.toString(),
                    Pattern.CASE_INSENSITIVE
                ),
                KEYWORD
            );
        }

        // Common class/type names.
        apply(
            output,
            Pattern.compile("\\b[A-Z][A-Za-z0-9_]*\\b"),
            TYPE
        );

        // Function names immediately before an opening parenthesis.
        apply(
            output,
            Pattern.compile("\\b[A-Za-z_][A-Za-z0-9_]*(?=\\s*\\()"),
            FUNCTION
        );

        return output;
    }

    private static String getKeywords(String language) {
        if (language.contains("python") || language.equals("py")) {
            return "and as assert async await break class continue def del elif else "
                + "except False finally for from global if import in is lambda None "
                + "nonlocal not or pass raise return self True try while with yield";
        }

        if (language.contains("javascript") ||
            language.equals("js") ||
            language.contains("typescript") ||
            language.equals("ts")) {
            return "async await break case catch class const continue debugger default "
                + "delete do else export extends false finally for from function if import "
                + "in instanceof let new null return static super switch this throw true "
                + "try typeof undefined var void while yield interface type enum implements";
        }

        if (language.contains("java")) {
            return "abstract assert boolean break byte case catch char class const continue "
                + "default do double else enum extends final finally float for if implements "
                + "import instanceof int interface long native new package private protected "
                + "public return short static strictfp super switch synchronized this throw "
                + "throws transient try void volatile while true false null";
        }

        if (language.contains("kotlin") || language.equals("kt")) {
            return "as break class continue do else false for fun if in interface is null "
                + "object package return super this throw true try typealias typeof val var "
                + "when while suspend data sealed open override private public internal";
        }

        if (language.contains("c++") ||
            language.contains("cpp") ||
            language.equals("c")) {
            return "auto break case char class const continue default delete do double else "
                + "enum extern false float for goto if inline int long namespace new nullptr "
                + "private protected public register return short signed sizeof static struct "
                + "switch template this throw true try typedef typename union unsigned using "
                + "virtual void volatile while";
        }

        if (language.contains("sql")) {
            return "SELECT FROM WHERE INSERT INTO VALUES UPDATE SET DELETE CREATE TABLE ALTER "
                + "DROP JOIN LEFT RIGHT INNER OUTER ON GROUP BY ORDER HAVING LIMIT OFFSET "
                + "AND OR NOT NULL PRIMARY KEY FOREIGN REFERENCES DISTINCT AS CASE WHEN THEN "
                + "ELSE END COUNT SUM AVG MIN MAX";
        }

        if (language.contains("html") ||
            language.contains("xml")) {
            return "html head body title meta link script style div span p a img form input "
                + "button label section main header footer nav article ul ol li table tr td th";
        }

        if (language.contains("css")) {
            return "important inherit initial unset none auto block inline flex grid absolute "
                + "relative fixed sticky solid dashed transparent";
        }

        if (language.contains("json")) {
            return "true false null";
        }

        return "abstract assert boolean break byte case catch char class const continue "
            + "default do double else enum extends final finally float for if implements "
            + "import instanceof int interface long new package private protected public "
            + "return short static super switch this throw throws try void volatile while "
            + "true false null var let const function async await return export default "
            + "from import def lambda self None";
    }

    private static void apply(
        SpannableString text,
        Pattern pattern,
        int color
    ) {
        Matcher matcher = pattern.matcher(text);

        while (matcher.find()) {
            text.setSpan(
                new ForegroundColorSpan(color),
                matcher.start(),
                matcher.end(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            );
        }
    }
}
