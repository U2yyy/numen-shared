package io.github.u2yyy.numenshared.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Collects the content deltas of one model call, independently of the playback queue. */
public final class StreamingSentenceBuffer {
    private final int limit;
    private final StringBuilder raw = new StringBuilder();
    private Pattern label;
    private int spokenEnd;

    public StreamingSentenceBuffer(int limit) {
        this.limit = limit;
    }

    public void beginTurn(String companionName) {
        reset();
        label = SentenceSplitter.label(companionName);
    }

    public List<String> append(String delta) {
        raw.append(delta);
        String accumulated = raw.toString();
        String stable = accumulated.substring(0, SentenceSplitter.stableEnd(accumulated, label));
        if (spokenEnd == 0 && SentenceSplitter.couldBePass(SentenceSplitter.canonical(stable, label, true))) {
            return List.of();
        }
        String text = SentenceSplitter.speech(stable, label, true);
        List<String> result = new ArrayList<>();
        int consumed = SentenceSplitter.split(text, spokenEnd, limit, true, result);
        if (!result.isEmpty()) spokenEnd = consumed;
        return result;
    }

    public List<String> finish(String finalContent) {
        String canonical = SentenceSplitter.canonical(finalContent, label, false);
        List<String> result = new ArrayList<>();
        if (!canonical.isBlank() && !SentenceSplitter.isPass(canonical)) {
            // Numen accumulates the same content for AssistantMessage that it sends in ModelDelta.
            SentenceSplitter.split(SentenceSplitter.speech(finalContent, label, false), spokenEnd, limit, false, result);
        }
        reset();
        return result;
    }

    public void reset() {
        raw.setLength(0);
        spokenEnd = 0;
    }
}
