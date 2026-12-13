package dev.glbbox.render;

/**
 * Half angle of the view cone a viewer is rendered with. Far from the box it is the configured wide cone; close to the box
 * the same angle covers a face that is far larger than anything on screen, so it narrows to {@code near}. A fast turn of the
 * view widens it again, so what is about to come into view is already drawn.
 */
public final class ViewCone {
    private ViewCone() {}

    /** The cone widens by this many times the angle the view turned between two render jobs. */
    public static final double TURN_LEAD = 4.0;

    /**
     * @param far      wide cone (rad), used from {@code 2 * nearDist} on
     * @param near     narrow cone (rad), used up to {@code nearDist}; {@code <= 0} or {@code >= far} turns narrowing off
     * @param nearDist blocks from the box up to which the narrow cone is used
     * @param dist     blocks from the eye to the box (0 inside it)
     * @param turn     angle (rad) the view turned since the previous job; NaN = unknown (no narrowing)
     */
    public static double halfAngle(double far, double near, double nearDist, double dist, double turn) {
        if (near <= 0 || near >= far || Double.isNaN(turn)) return far;
        double t = nearDist <= 0 ? 1 : Math.max(0, Math.min(1, (dist - nearDist) / nearDist));
        double a = near + (far - near) * t;
        return Math.min(far, a + TURN_LEAD * Math.max(0, turn));
    }

    /** Distance from a point to the axis-aligned box [0,sx]x[0,sy]x[0,sz] (0 when inside). */
    public static double distToBox(double x, double y, double z, double sx, double sy, double sz) {
        double dx = Math.max(Math.max(-x, x - sx), 0), dy = Math.max(Math.max(-y, y - sy), 0), dz = Math.max(Math.max(-z, z - sz), 0);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
