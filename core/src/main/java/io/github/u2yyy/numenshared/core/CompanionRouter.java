package io.github.u2yyy.numenshared.core;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Candidates are in server order, which also breaks distance ties. */
public final class CompanionRouter {
    public record Companion(UUID id, String name, boolean sameDimension, double distance) {}

    private CompanionRouter() {}

    public static List<UUID> route(List<Companion> companions, String text) {
        if (companions.isEmpty()) return List.of();
        if (companions.size() == 1) return List.of(companions.get(0).id());

        var longestFirst = companions.stream()
                .sorted(Comparator.comparingInt((Companion c) -> c.name().length()).reversed()).toList();
        Set<UUID> named = new LinkedHashSet<>();
        for (int i = 0; i < text.length(); i++) {
            if (i > 0 && nameChar(text.charAt(i - 1))) continue;
            for (Companion companion : longestFirst) {
                String name = companion.name();
                int end = i + name.length();
                if (text.regionMatches(true, i, name, 0, name.length())
                        && (end == text.length() || !nameChar(text.charAt(end)))) {
                    named.add(companion.id());
                    i = end - 1;
                    break;
                }
            }
        }
        if (!named.isEmpty()) return List.copyOf(named);
        Companion closest = companions.stream().filter(Companion::sameDimension)
                .min(Comparator.comparingDouble(Companion::distance)).orElse(companions.get(0));
        return List.of(closest.id());
    }

    // Minecraft names may touch Chinese prose. Do not match inside a longer player name.
    private static boolean nameChar(char c) {
        return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_';
    }
}
