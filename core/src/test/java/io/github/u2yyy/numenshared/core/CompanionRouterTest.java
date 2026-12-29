package io.github.u2yyy.numenshared.core;

import io.github.u2yyy.numenshared.core.CompanionRouter.Companion;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CompanionRouterTest {
    private final Companion ann = new Companion(UUID.randomUUID(), "Ann", true, 2);
    private final Companion anna = new Companion(UUID.randomUUID(), "Anna", true, 12);
    private final Companion fox = new Companion(UUID.randomUUID(), "Fox", false, 1);

    @Test void noCompanions() {
        assertEquals(List.of(), CompanionRouter.route(List.of(), "@Ann"));
    }

    @Test void singleEvenInAnotherDimension() {
        assertEquals(List.of(fox.id()), CompanionRouter.route(List.of(fox), "过来"));
    }

    @Test void mentionsOverrideDistanceAndDimensionWithoutRepeating() {
        assertEquals(List.of(fox.id(), anna.id()),
                CompanionRouter.route(List.of(ann, anna, fox), "@fOx，叫上ANNA一起，Fox！"));
    }

    @Test void longerNameWinsButSeparateMentionsStillCount() {
        var both = List.of(ann, anna);
        assertEquals(List.of(anna.id()), CompanionRouter.route(both, "Anna过来"));
        assertEquals(List.of(anna.id(), ann.id()), CompanionRouter.route(both, "@Anna @Ann"));
        assertEquals(List.of(ann.id()), CompanionRouter.route(both, "Joanna and Anna_2"));
    }

    @Test void nearestInSameDimensionAndStableTies() {
        var other = new Companion(UUID.randomUUID(), "Bob", true, 2);
        assertEquals(List.of(ann.id()), CompanionRouter.route(List.of(fox, anna, ann, other), "hi"));
    }

    @Test void firstIfAllAreElsewhere() {
        var far = new Companion(UUID.randomUUID(), "Far", false, 30);
        assertEquals(List.of(far.id()), CompanionRouter.route(List.of(far, fox), "hi"));
    }
}
