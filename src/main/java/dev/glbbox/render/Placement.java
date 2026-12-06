package dev.glbbox.render;

import dev.glbbox.glb.Mat4;

/** Computes the model-space -> box-local transform (fit, scale, rotation, offset, grounding). */
public final class Placement {
    private Placement() {}

    /** 3x3x3 convenience overload. */
    public static double[] compute(float[] b, double scale, double fitSize, boolean ground,
                                   double offX, double offY, double offZ, double yaw, double pitch, double roll) {
        return compute(b, scale, fitSize, ground, offX, offY, offZ, yaw, pitch, roll, 3, 3, 3);
    }

    /**
     * @param b       model bounds {min xyz, max xyz[, median lowest y]} or null for "no fitting" (1 unit = 1 block)
     * @param scale   user scale multiplier
     * @param fitSize longest model extent after fitting, in blocks; &lt;= 0 means "auto": fill the box (95%)
     * @param ground  stand the model on the box floor: its usual lowest point (feet) sits exactly at y = 0
     */
    public static double[] compute(float[] b, double scale, double fitSize, boolean ground,
                                   double offX, double offY, double offZ, double yaw, double pitch, double roll,
                                   int sx, int sy, int sz) {
        double cx = 0, cy = 0, cz = 0, s = scale;
        if (b != null) {
            double ex = b[3] - b[0], ey = b[4] - b[1], ez = b[5] - b[2];
            cx = (b[0] + b[3]) / 2.0;
            cz = (b[2] + b[5]) / 2.0;
            double floorRef = b.length > 6 ? b[6] : b[1];
            cy = ground ? floorRef : (b[1] + b[4]) / 2.0;
            if (fitSize > 0) {
                double ext = Math.max(ex, Math.max(ey, ez));
                if (ext > 1e-9) s = scale * fitSize / ext;
            } else {
                // auto: the largest uniform scale at which a single pose fits the box (5% margin). Travelling
                // around during the animation is not counted, so a very mobile animation may touch the edges;
                // use an explicit size (fit <name> anim <blocks>) to guarantee nothing is cut off.
                double height = b.length > 9 ? b[9] : ey;
                double wx = b.length > 9 ? b[7] : ex, wz = b.length > 9 ? b[8] : ez;
                double h = Math.sqrt(wx * wx + wz * wz);
                double k = Double.MAX_VALUE;
                if (height > 1e-9) k = Math.min(k, sy * 0.95 / height);
                if (h > 1e-9) k = Math.min(k, Math.min(sx, sz) * 0.95 / h);
                if (k != Double.MAX_VALUE) s = scale * k;
            }
        }
        double ty = ground ? 0.0 : sy / 2.0;
        double[] t1 = Mat4.translate(-cx, -cy, -cz);
        double[] sc = Mat4.scale(s);
        double[] rot = Mat4.rotation(yaw, pitch, roll);
        double[] t2 = Mat4.translate(sx / 2.0 + offX, ty + offY, sz / 2.0 + offZ);
        return Mat4.mul(t2, Mat4.mul(rot, Mat4.mul(sc, t1)));
    }
}
