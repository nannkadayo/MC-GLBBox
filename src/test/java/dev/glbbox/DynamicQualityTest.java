package dev.glbbox;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.glbbox.box.BoxManager;
import org.junit.jupiter.api.Test;

class DynamicQualityTest {
    @Test
    void farQualityMustDivideTheNearOne() {
        assertDoesNotThrow(() -> BoxManager.checkDynamic(6, 3));   // x36 / x9
        assertDoesNotThrow(() -> BoxManager.checkDynamic(6, 2));   // x36 / x4
        assertDoesNotThrow(() -> BoxManager.checkDynamic(4, 2));   // x16 / x4
        assertThrows(IllegalArgumentException.class, () -> BoxManager.checkDynamic(6, 4)); // x36 / x16
        assertThrows(IllegalArgumentException.class, () -> BoxManager.checkDynamic(3, 3)); // same quality
        assertThrows(IllegalArgumentException.class, () -> BoxManager.checkDynamic(3, 6)); // far finer than near
    }
}
