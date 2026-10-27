package lld.cases.notifications;

import java.util.Map;

/** Minimal {@code {name}} substitution. A missing parameter or an unclosed brace is an error, never silent blank text. */
public final class Template {
    private Template() { }

    public static String render(String template, Map<String, String> params) {
        StringBuilder out = new StringBuilder(template.length() + 16);
        int i = 0;
        while (i < template.length()) {
            char c = template.charAt(i);
            if (c != '{') {
                out.append(c);
                i++;
                continue;
            }
            int close = template.indexOf('}', i);
            if (close < 0) {
                throw new IllegalArgumentException("unclosed '{' at index " + i);
            }
            String name = template.substring(i + 1, close);
            String value = params.get(name);
            if (value == null) {
                throw new IllegalArgumentException("missing template parameter: " + name);
            }
            out.append(value);
            i = close + 1;
        }
        return out.toString();
    }
}
