package io.github.u2yyy.numenshared.core;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SentenceSplitterTest {
    @Test void markdownAndPrefix() {
        assertEquals(List.of("你好！","一起走？","出发。"),
                SentenceSplitter.split("## **Aria**：你好！[一起走](https://example.org)？\n- 出发。", "Aria", 180));
        assertEquals(List.of("“你好！”", "走吧。"), SentenceSplitter.split("“你好！”走吧。","Aria",180));
        assertEquals("去村庄", SentenceSplitter.clean("<Aria> 去村庄", "Aria"));
    }

    @Test void decimalsAbbreviationsAndUnicode() {
        assertEquals(List.of("Dr. Lee has 3.14 apples.", "Try e.g. bread!"),
                SentenceSplitter.split("Dr. Lee has 3.14 apples. Try e.g. bread!", "Aria", 180));
        assertEquals(List.of("🙂好", "啊"), SentenceSplitter.split("🙂好啊","Aria",2));
    }

    @Test void filterOnlyWholePass() {
        assertTrue(SentenceSplitter.split("Aria: **(Pass.)**", "Aria", 180).isEmpty());
        assertEquals("PASS me food", SentenceSplitter.clean("PASS me food","Aria"));
    }

    @Test void skipStandalonePunctuationAndMergeLeadingEllipsis() {
        assertEquals(List.of("……我就回头看了眼羊啊！"),
                SentenceSplitter.split("……我就回头看了眼羊啊！", "Aria", 180));
        assertEquals(List.of("... 你好！", "……走吧！"),
                SentenceSplitter.split("... 你好！ ……走吧！ ……", "Aria", 180));
        assertTrue(SentenceSplitter.split("……", "Aria", 180).isEmpty());
        assertTrue(SentenceSplitter.split("！？", "Aria", 180).isEmpty());
        assertTrue(SentenceSplitter.split("...", "Aria", 180).isEmpty());
        assertEquals(List.of("好"), SentenceSplitter.split("好。", "Aria", 1));
    }
}
