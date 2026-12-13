package dev.glbbox.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ViewConeTest {
    private static final double FAR = Math.toRadians(105), NEAR = Math.toRadians(70);

    @Test
    void narrowWhenCloseWideWhenFar() {
        assertEquals(NEAR, ViewCone.halfAngle(FAR, NEAR, 1.5, 0.5, 0), 1e-9);
        assertEquals(NEAR, ViewCone.halfAngle(FAR, NEAR, 1.5, 1.5, 0), 1e-9);
        assertEquals(FAR, ViewCone.halfAngle(FAR, NEAR, 1.5, 3.0, 0), 1e-9);
        double mid = ViewCone.halfAngle(FAR, NEAR, 1.5, 2.25, 0);
        assertTrue(mid > NEAR && mid < FAR);
    }

    @Test
    void turningWidensAndUnknownTurnDoesNotNarrow() {
        double w = ViewCone.halfAngle(FAR, NEAR, 1.5, 0.5, Math.toRadians(5));
        assertEquals(NEAR + ViewCone.TURN_LEAD * Math.toRadians(5), w, 1e-9);
        assertEquals(FAR, ViewCone.halfAngle(FAR, NEAR, 1.5, 0.5, Math.toRadians(30)), 1e-9);
        assertEquals(FAR, ViewCone.halfAngle(FAR, NEAR, 1.5, 0.5, Double.NaN), 1e-9);
    }

    @Test
    void offWhenNearIsZeroOrNotNarrower() {
        assertEquals(FAR, ViewCone.halfAngle(FAR, 0, 1.5, 0.1, 0), 1e-9);
        assertEquals(FAR, ViewCone.halfAngle(FAR, FAR, 1.5, 0.1, 0), 1e-9);
    }

    @Test
    void distanceToBox() {
        assertEquals(0, ViewCone.distToBox(1, 1, 1, 4, 4, 4), 1e-9);
        assertEquals(0.5, ViewCone.distToBox(-0.5, 1, 1, 4, 4, 4), 1e-9);
        assertEquals(5, ViewCone.distToBox(7, 8, 1, 4, 4, 4), 1e-9);
    }
}
