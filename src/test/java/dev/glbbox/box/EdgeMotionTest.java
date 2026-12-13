package dev.glbbox.box;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EdgeMotionTest {
    // a 4x4x4 box; the north face (disp 0, normal z, plane at z = 0), seam on the x axis at x = 4; the eye is east of the corner and in front
    private static final double[] EXT = {4, 4, 4};
    private static final double[] EYE = {5.0, 2.0, -1.0};

    @Test
    void approachingTheCornerIsFullyOn() {
        // the radial direction from the edge line (x = 4, z = 0) to the eye is (+1, -1)/sqrt2: moving the opposite way is approaching
        double[] v = {-1, 0, 1};
        assertEquals(1.0, EdgeMotion.activation(0.6, EYE, v, EXT, 0, 0), 1e-9);
        double[] away = {1, 0, -1};
        assertEquals(1.0, EdgeMotion.activation(0.6, EYE, away, EXT, 0, 0), 1e-9);
    }

    @Test
    void circlingOrSlidingAlongTheEdgeIsOff() {
        double[] around = {1, 0, 1};     // tangential to the radial direction
        assertEquals(0.0, EdgeMotion.activation(0.6, EYE, around, EXT, 0, 0), 1e-9);
        double[] along = {0, 2, 0};      // along the edge line (y)
        assertEquals(0.0, EdgeMotion.activation(0.6, EYE, along, EXT, 0, 0), 1e-9);
    }

    @Test
    void zeroThresholdAndSlowMovementKeepTheOldBehaviour() {
        assertEquals(1.0, EdgeMotion.activation(0.0, EYE, new double[]{1, 0, 1}, EXT, 0, 0), 1e-9);
        assertEquals(1.0, EdgeMotion.activation(0.6, EYE, new double[]{0.05, 0, 0.05}, EXT, 0, 0), 1e-9);
    }

    @Test
    void inBetweenIsSmooth() {
        double[] v = {1.0, 0, 0.01};  // about 70% radial
        double a = EdgeMotion.activation(0.8, EYE, v, EXT, 0, 0);
        assertTrue(a > 0 && a < 1, "partial: " + a);
    }
}
