package com.ankilite;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders Anki card templates: {{Field}}, {{#Field}}..{{/Field}}, {{^Field}}..{{/Field}},
 * {{FrontSide}}, and the filters cloze, text, hint, furigana, kana, kanji, tts, type.
 * Produces plain HTML with no modern JavaScript, so it works on old WebViews.
 */
final class TemplateRenderer {
    // Innermost cloze first: content may not contain another "{{cN::"
    private static final String NO_OPEN = "(?:(?!\\{\\{c\\d+::)[\\s\\S])";
    private static final Pattern CLOZE = Pattern.compile(
            "\\{\\{c(\\d+)::(" + NO_OPEN + "*?)(?:::(" + NO_OPEN + "*?))?\\}\\}");
    private static final Pattern FURI = Pattern.compile(" ?([^ >]+?)\\[(.+?)\\]");
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");

    private final Map<String, String> fields;
    private final int clozeOrd;      // 1-based cloze number for this card
    private final boolean answer;
    private final String frontSide;
    private int hintCounter = 0;

    private TemplateRenderer(Map<String, String> fields, int clozeOrd, boolean answer, String frontSide) {
        this.fields = fields;
        this.clozeOrd = clozeOrd;
        this.answer = answer;
        this.frontSide = frontSide;
    }

    /** cardOrd is 0-based (card.ord). */
    static String render(String template, Map<String, String> fields, int cardOrd, boolean answer, String frontSide) {
        return new TemplateRenderer(fields, cardOrd + 1, answer, frontSide).section(template == null ? "" : template);
    }

    private String section(String s) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (true) {
            int a = s.indexOf("{{", i);
            if (a < 0) { out.append(s, i, s.length()); break; }
            int b = s.indexOf("}}", a + 2);
            if (b < 0) { out.append(s, i, s.length()); break; }
            out.append(s, i, a);
            String tag = s.substring(a + 2, b).trim();
            i = b + 2;
            if (tag.isEmpty()) continue;
            char c = tag.charAt(0);
            if (c == '#' || c == '^') {
                String name = tag.substring(1).trim();
                int[] close = findClose(s, i, name);
                String inner = close == null ? s.substring(i) : s.substring(i, close[0]);
                i = close == null ? s.length() : close[1];
                if ((c == '#') == nonEmpty(name)) out.append(section(inner));
            } else if (c == '/' || c == '!' || c == '=') {
                // stray close tag, comment or delimiter change: ignore
            } else {
                out.append(replace(tag));
            }
        }
        return out.toString();
    }

    /** Returns {startOfCloseTag, endOfCloseTag} for the matching {{/name}}. */
    private static int[] findClose(String s, int from, String name) {
        int depth = 1;
        int i = from;
        while (true) {
            int a = s.indexOf("{{", i);
            if (a < 0) return null;
            int b = s.indexOf("}}", a + 2);
            if (b < 0) return null;
            String tag = s.substring(a + 2, b).trim();
            i = b + 2;
            if (tag.length() < 2) continue;
            char c = tag.charAt(0);
            String n = tag.substring(1).trim();
            if (!n.equals(name)) continue;
            if (c == '#' || c == '^') depth++;
            else if (c == '/' && --depth == 0) return new int[]{a, b + 2};
        }
    }

    private boolean nonEmpty(String name) {
        String v = fields.get(name);
        if (v == null) return false;
        String t = TAGS.matcher(v).replaceAll("").replace("&nbsp;", " ").trim();
        // images/audio count as content even though stripping tags removes them
        return !t.isEmpty() || v.contains("<img") || v.contains("[sound:");
    }

    private String replace(String tag) {
        if (tag.equals("FrontSide")) return frontSide == null ? "" : frontSide;
        int idx = tag.lastIndexOf(':');
        String name = idx < 0 ? tag : tag.substring(idx + 1).trim();
        List<String> filters = idx < 0 ? new ArrayList<String>()
                : new ArrayList<>(Arrays.asList(tag.substring(0, idx).split(":")));
        String v = fields.get(name);
        if (v == null) return "";
        if (!filters.isEmpty() && filters.get(0).trim().equals("type")) {
            return ""; // type-in-the-answer is not supported; card still works by self-grading
        }
        for (int k = filters.size() - 1; k >= 0; k--) v = filter(filters.get(k).trim(), v);
        return v;
    }

    private String filter(String f, String v) {
        if (f.equals("cloze") || f.equals("cloze-only")) return cloze(v);
        if (f.equals("text")) return TAGS.matcher(v).replaceAll("");
        if (f.equals("hint")) {
            hintCounter++;
            return "<a class=\"hint\" href=\"#\" onclick=\"this.style.display='none';"
                    + "document.getElementById('hint" + hintCounter + "').style.display='block';return false;\">Show hint</a>"
                    + "<div id=\"hint" + hintCounter + "\" class=\"hint\" style=\"display:none\">" + v + "</div>";
        }
        if (f.equals("furigana")) return FURI.matcher(v).replaceAll("<ruby><rb>$1</rb><rt>$2</rt></ruby>");
        if (f.equals("kana")) return FURI.matcher(v).replaceAll("$2");
        if (f.equals("kanji")) return FURI.matcher(v).replaceAll("$1");
        if (f.startsWith("tts")) return "";
        return v;
    }

    String cloze(String v) {
        String cur = v;
        while (true) {
            Matcher m = CLOZE.matcher(cur);
            StringBuffer sb = new StringBuffer();
            boolean any = false;
            while (m.find()) {
                any = true;
                int n = Integer.parseInt(m.group(1));
                String txt = m.group(2);
                String hint = m.group(3);
                String rep;
                if (txt.startsWith("image-occlusion:")) {
                    rep = "";
                } else if (n == clozeOrd) {
                    rep = answer
                            ? "<span class=\"cloze\">" + txt + "</span>"
                            : "<span class=\"cloze\">[" + (hint != null && !hint.isEmpty() ? hint : "...") + "]</span>";
                } else {
                    rep = "<span class=\"cloze-inactive\">" + txt + "</span>";
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            m.appendTail(sb);
            if (!any) return cur;
            cur = sb.toString();
        }
    }
}
