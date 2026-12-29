package io.github.u2yyy.numenshared.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SentenceSplitter {
    private static final Pattern ABBREVIATION = Pattern.compile("(?i)\\b(?:mr|mrs|ms|dr|prof|sr|jr|etc|vs|[a-z]|(?:[a-z]\\.)+[a-z])\\.$");
    private static final Pattern LINK = Pattern.compile("!?\\[([^\\]]+)]\\([^)]*\\)");
    private static final Pattern STREAM_LINK = Pattern.compile(LINK.pattern() + "|!?\\[[^\\]]*(?:](?:\\([^)]*)?)?\\z");
    private static final Pattern LINE_MARKUP = Pattern.compile("(?m)^\\h*(?:#{1,6}|>|[-+*])\\h+");
    private static final Pattern INLINE_MARKUP = Pattern.compile("[*~\u0060]|(?<!\\w)_+|_+(?!\\w)");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final Pattern PASS_EDGES = Pattern.compile("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$");
    private static final String CLOSING = "。！？!?…’”」\"";

    private SentenceSplitter() {}

    public static String clean(String raw, String name) {
        String text = SPACE.matcher(canonical(raw, label(name), false)).replaceAll(" ").strip();
        return isPass(text) ? "" : text;
    }

    static Pattern label(String name) {
        String quoted = Pattern.quote(name);
        return Pattern.compile("(?iu)^\\s*(?:<" + quoted + ">\\s*[:：]?|" + quoted + "\\s*[:：])");
    }

    private static String stripMarkup(String text) {
        return INLINE_MARKUP.matcher(LINE_MARKUP.matcher(text).replaceAll("")).replaceAll("");
    }

    static String canonical(String raw, Pattern label, boolean partial) {
        return withoutLabel(stripMarkup(LINK.matcher(raw).replaceAll("$1")), label, partial);
    }

    private static String withoutLabel(String text, Pattern label, boolean partial) {
        var prefix = label.matcher(text);
        if (prefix.lookingAt()) return text.substring(prefix.end());
        // A split name must have a chance to receive its closing bracket or colon.
        return partial && prefix.hitEnd() ? "" : text;
    }

    static String speech(String raw, Pattern label, boolean partial) {
        String withLinkLabels = LINK.matcher(raw).replaceAll(link -> {
            // Keep a bang that could already have closed a spoken sentence before the link arrived.
            int start = link.start();
            boolean spokenBang = raw.charAt(start) == '!' && stableBang(raw, start, label);
            return Matcher.quoteReplacement((spokenBang ? "!" : "") + link.group(1));
        });
        return SPACE.matcher(withoutLabel(stripMarkup(withLinkLabels), label, partial))
                .replaceAll(space -> space.group().indexOf('\n') >= 0 || space.group().indexOf('\r') >= 0 ? "\n" : " ")
                .stripLeading();
    }

    private static boolean stableBang(String raw, int index, Pattern label) {
        return index > 0 && !Character.isWhitespace(raw.charAt(index - 1))
                && !couldBePass(canonical(raw.substring(0, index), label, true));
    }

    static int stableEnd(String raw, Pattern label) {
        int end = raw.length();
        var links = STREAM_LINK.matcher(raw);
        while (links.find()) {
            if (links.start(1) >= 0) continue;
            end = links.start();
            if (raw.charAt(end) == '!' && stableBang(raw, end, label)) end++;
        }
        if (end == raw.length() && end > 0 && raw.charAt(end - 1) == '!' && !stableBang(raw, end - 1, label)) end--;
        // An underscore can become part of a word. A surrogate pair may span two deltas.
        while (end > 0 && raw.charAt(end - 1) == '_') end--;
        if (end > 0 && Character.isHighSurrogate(raw.charAt(end - 1))) end--;
        return end;
    }

    static boolean isPass(String text) {
        return "PASS".equalsIgnoreCase(PASS_EDGES.matcher(text).replaceAll(""));
    }

    static boolean couldBePass(String text) {
        String bare = PASS_EDGES.matcher(text).replaceAll("");
        return "PASS".regionMatches(true, 0, bare, 0, bare.length());
    }

    private static boolean isSpeakable(int cp) {
        return Character.isLetter(cp) || switch (Character.getType(cp)) {
            case Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true;
            default -> false;
        };
    }

    public static List<String> split(String raw, String name, int limit) {
        Pattern prefix = label(name);
        if (isPass(canonical(raw, prefix, false))) return List.of();
        String text = speech(raw, prefix, false);
        List<String> result = new ArrayList<>();
        split(text, 0, limit, false, result);
        return result;
    }

    static int split(String text, int start, int limit, boolean partial, List<String> result) {
        if (start > 0 && start < text.length() && CLOSING.indexOf(text.charAt(start - 1)) >= 0) {
            while (start < text.length() && CLOSING.indexOf(text.charAt(start)) >= 0) start++;
        }
        int count = 0;
        boolean speakable = false;
        for (int i = start; i < text.length();) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            count++;
            speakable |= isSpeakable(cp);
            boolean terminal = speakable && "。！？!?；;…\n".indexOf(cp) >= 0;
            if (speakable && cp == '.' && (i == text.length() ? !partial : Character.isWhitespace(text.charAt(i)))) {
                terminal = !ABBREVIATION.matcher(text).region(start, i).find();
            }
            while (terminal && cp != '\n' && count < limit && i < text.length() && CLOSING.indexOf(text.charAt(i)) >= 0) {
                count++;
                i++;
            }
            if (count >= limit || terminal || !partial && i == text.length()) {
                if (speakable) result.add(text.substring(start, i).strip());
                start = i;
                count = 0;
                speakable = false;
            }
        }
        return start;
    }
}
