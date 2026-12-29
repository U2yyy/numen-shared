package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class WakeKeywordFilterTest {
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID();

    @Test void emptyAlwaysAllowsMultiplayer() {
        var filter = new WakeKeywordFilter(List.of(), 0);
        assertTrue(filter.accept(a, "hi", true, 0));
        assertTrue(filter.accept(b, "你好", true, 9999999));
    }

    @Test void perSpeakerWindow() {
        var filter = new WakeKeywordFilter(List.of("Aria"), 20000);
        assertFalse(filter.accept(a, "hi", true, 0));
        assertTrue(filter.accept(a, "Hey ARIA", true, 100));
        assertFalse(filter.accept(b, "hi", true, 200));
        assertTrue(filter.accept(a, "hello", true, 20099));
        assertFalse(filter.accept(a, "hello", true, 40099));
        assertTrue(filter.accept(b, "hi", false, 40100));
        filter.forget(b);
        assertFalse(filter.accept(b, "hi", true, 40101));
    }
}
