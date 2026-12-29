package io.github.u2yyy.numenshared.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class SentenceSplitter {
    private static final Pattern ABBREVIATION = Pattern.compile("(?i)\\b(?:mr|mrs|ms|dr|prof|sr|jr|etc|vs|[a-z]|(?:[a-z]\\.)+[a-z])\\.$");

    private SentenceSplitter() {}

    public static String clean(String raw, String name) {
        String label = Pattern.quote(name);
        String text = raw.replaceAll("!?\\[([^\\]]+)]\\([^)]*\\)", "$1")
                .replaceAll("(?m)^\\h*(?:#{1,6}|>|[-+*])\\h+", "")
                .replaceAll("[*~\u0060]|(?<!\\w)_+|_+(?!\\w)", "")
                .replaceAll("(?iu)^\\s*(?:<" + label + ">\\s*[:：]?|" + label + "\\s*[:：])", "")
                .replaceAll("\\s+", " ").strip();
        return text.matches("(?i)[^\\p{L}\\p{N}]*PASS[^\\p{L}\\p{N}]*") ? "" : text;
    }

    private static boolean isSpeakable(int cp) {
        return Character.isLetter(cp) || switch (Character.getType(cp)) {
            case Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true;
            default -> false;
        };
    }

    public static List<String> split(String raw, String name, int limit) {
        String text = clean(raw, name);
        List<String> result = new ArrayList<>();
        int start = 0;
        int count = 0;
        boolean speakable = false;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            count++;
            speakable |= isSpeakable(cp);
            boolean terminal = speakable && "。！？!?；;…".indexOf(cp) >= 0;
            if (speakable && cp == '.' && (i == text.length() || Character.isWhitespace(text.charAt(i)))) {
                terminal = !ABBREVIATION.matcher(text).region(start, i).find();
            }
            while (terminal && count < limit && i < text.length() && "。！？!?…’”」\"".indexOf(text.charAt(i)) >= 0) {
                count++;
                i++;
            }
            if (count >= limit || terminal || i == text.length()) {
                if (speakable) result.add(text.substring(start, i).strip());
                start = i;
                count = 0;
                speakable = false;
            }
        }
        return result;
    }
}
