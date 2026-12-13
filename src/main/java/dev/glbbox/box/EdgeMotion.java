package dev.glbbox.box;

/**
 * Decides how much of the parallax edge weakening applies, from how the viewer is moving relative to the corner.
 *
 * <p>The gap that sliding opens at a seam grows when the camera comes closer to the corner or backs away from it, and is not
 * the problem when the camera circles around it. So the weakening is applied in proportion to the share of the camera's
 * velocity that is radial, in the plane perpendicular to the edge line: toward or away from the corner. Moving along the
 * edge, or around it, keeps the full correction.
 */
final class EdgeMotion {
    /** Below this speed (blocks/s) the direction means nothing, and the weakening applies in full (it does little then anyway). */
    static final double MIN_SPEED = 0.25;
    /** The radial share goes from "off" to "fully on" over this width, ending at the configured threshold. */
    static final double RAMP = 0.2;

    private EdgeMotion() { }

    /**
     * @param motion threshold in 0..1: the radial share of the velocity from which the weakening is fully on (0 = always on)
     * @param eye    the eye in box-local blocks; vel its velocity (blocks/s, same axes)
     * @param ext    the box size along x, y, z
     * @param disp   display facing code of the face (0 N, 1 S, 2 W, 3 E, 4 up, 5 down)
     * @param axis   the face axis whose seam is considered (the eye is outside the box along it)
     * @return 0..1: the share of the weakening to apply
     */
    static double activation(double motion, double[] eye, double[] vel, double[] ext, int disp, int axis) {
        if (motion <= 0) return 1.0;
        double speed = Math.sqrt(vel[0] * vel[0] + vel[1] * vel[1] + vel[2] * vel[2]);
        if (speed < MIN_SPEED) return 1.0;
        int nAxis = disp < 2 ? 2 : disp < 4 ? 0 : 1;           // the face's normal axis
        if (axis == nAxis) return 1.0;
        double n0 = disp == 1 || disp == 3 || disp == 4 ? ext[nAxis] : 0.0; // where the face plane is along it
        double eA = eye[axis] < 0 ? 0.0 : ext[axis];            // the seam on this axis
        double r0 = eye[axis] - eA, r1 = eye[nAxis] - n0;       // from the edge line to the eye, perpendicular to the line
        double rl = Math.sqrt(r0 * r0 + r1 * r1);
        if (rl < 1e-3) return 1.0;
        double radial = (vel[axis] * r0 + vel[nAxis] * r1) / rl;
        double f = Math.abs(radial) / speed;
        return Math.max(0.0, Math.min(1.0, (f - (motion - RAMP)) / RAMP));
    }
}
