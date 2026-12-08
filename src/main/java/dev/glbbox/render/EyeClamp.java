package dev.glbbox.render;

/**
 * Debug helper behind {@code /glbbox quality <box> mindist}: one virtual eye shared by every face of the box.
 *
 * <p>Through a window the picture shrinks towards the point under the eye as the eye nears the face plane
 * (t = dE / depth in {@link FaceView#project}). To stop that, the eye used for rendering is kept at least {@code m}
 * blocks away from the box: an eye closer than that is pushed straight away from the nearest point of the box.
 *
 * <p>Two properties matter. It is one point for all six faces (two faces seen at once, near an edge, only join up
 * when both are drawn for the same eye), and the map {@code real eye -> virtual eye} is continuous, so the picture
 * never jumps while the player walks along or around the box (pushing axis by axis jumps at every edge and corner).
 */
public final class EyeClamp {
    private EyeClamp() {}

    /**
     * @param e box-local eye position; the box volume is [0,sx]x[0,sy]x[0,sz]
     * @param m minimum distance in blocks (<= 0 returns the eye unchanged)
     * @return the eye to render with (a new array)
     */
    public static double[] pushOut(double[] e, int sx, int sy, int sz, double m) {
        double[] r = e.clone();
        if (m <= 0) return r;
        double[] size = {sx, sy, sz};
        // the map plane sits PLANE_OFFSET outside the box surface; measure the distance from the plane
        double lim = m + FaceGeometry.PLANE_OFFSET;
        double[] d = new double[3];
        double dist2 = 0;
        for (int i = 0; i < 3; i++) {
            double nearest = Math.max(0.0, Math.min(size[i], e[i]));
            d[i] = e[i] - nearest;
            dist2 += d[i] * d[i];
        }
        double dist = Math.sqrt(dist2);
        // inside the box (or on its surface) no face is in front of the eye: nothing to keep from shrinking
        if (dist <= 1e-9 || dist >= lim) return r;
        double k = lim / dist;
        for (int i = 0; i < 3; i++) r[i] = e[i] - d[i] + d[i] * k; // nearest point + (e - nearest) scaled out to lim
        return r;
    }
}
