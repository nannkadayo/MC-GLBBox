package dev.glbbox.box;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LodSpreadTest {
    /** Face 0: 3 x 2 blocks (units 0..5), face 1: 2 x 2 blocks (units 6..9). */
    private static final int[] UB = {0, 6, 10};
    private static final int[] UC = {3, 2};

    @Test
    void nearAndFarTilesOfTheSameBlockShareAUnit() {
        // near level 5 maps per block, far level 3 maps per block: block (bu 2, bv 1) of face 0
        int near = BoxRuntime.unitIndex(UB, UC, 0, 2 * 5 + 4, 1 * 5, 5);
        int far = BoxRuntime.unitIndex(UB, UC, 0, 2 * 3 + 1, 1 * 3 + 2, 3);
        assertEquals(1 * 3 + 2, near);
        assertEquals(near, far);
    }

    @Test
    void secondFaceIsOffsetByItsBase() {
        assertEquals(6, BoxRuntime.unitIndex(UB, UC, 1, 0, 0, 4));
        assertEquals(9, BoxRuntime.unitIndex(UB, UC, 1, 7, 7, 4));
    }

    @Test
    void neighbouringBlocksAreDifferentUnits() {
        assertEquals(0, BoxRuntime.unitIndex(UB, UC, 0, 4, 4, 5));
        assertEquals(1, BoxRuntime.unitIndex(UB, UC, 0, 5, 4, 5));
        assertEquals(3, BoxRuntime.unitIndex(UB, UC, 0, 4, 5, 5));
    }
}
