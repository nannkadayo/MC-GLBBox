package dev.glbbox;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.glbbox.box.BoxManager;
import org.junit.jupiter.api.Test;

class DynamicQualityTest {
    @Test
    void farQualityMustBeCoarserThanTheNearOne() {
        assertDoesNotThrow(() -> BoxManager.checkDynamic(6, 3));   // x36 / x9
        assertDoesNotThrow(() -> BoxManager.checkDynamic(6, 2));   // x36 / x4
        assertDoesNotThrow(() -> BoxManager.checkDynamic(5, 3));   // x25 / x9 (not dividing: hosted far level)
        assertDoesNotThrow(() -> BoxManager.checkDynamic(11, 1));  // x121 / standard
        assertThrows(IllegalArgumentException.class, () -> BoxManager.checkDynamic(3, 3)); // same quality
        assertThrows(IllegalArgumentException.class, () -> BoxManager.checkDynamic(3, 6)); // far finer than near
    }
}
