package io.github.u2yyy.numenshared.core;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class WakeKeywordFilter {
    private final List<String> keywords;
    private final int windowMs;
    private final Map<UUID, Long> accepted = new HashMap<>();

    public WakeKeywordFilter(List<String> keywords, int windowMs) {
        this.keywords = keywords.stream().map(k -> k.strip().toLowerCase(Locale.ROOT)).toList();
        this.windowMs = windowMs;
    }

    public boolean accept(UUID speaker, String text, boolean multiplayer, long now) {
        if (keywords.isEmpty()) return true;
        Long last = accepted.get(speaker);
        if (multiplayer && (last == null || now - last >= windowMs)
                && !keywords.stream().anyMatch(text.toLowerCase(Locale.ROOT)::contains)) return false;
        accepted.put(speaker, now);
        return true;
    }

    public void forget(UUID speaker) { accepted.remove(speaker); }
}
