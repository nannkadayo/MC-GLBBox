package dev.glbbox.glb;

/** Tiny column-major 4x4 matrix helpers (double precision, glTF layout: element(row r, col c) = m[c*4+r]). */
public final class Mat4 {
    private Mat4() {}

    public static double[] identity() {
        double[] m = new double[16];
        m[0] = m[5] = m[10] = m[15] = 1;
        return m;
    }

    /** out = a * b. {@code out} must not alias a or b. */
    public static void mul(double[] a, double[] b, double[] out) {
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) {
                double s = 0;
                for (int k = 0; k < 4; k++) s += a[k * 4 + r] * b[c * 4 + k];
                out[c * 4 + r] = s;
            }
        }
    }

    public static double[] mul(double[] a, double[] b) {
        double[] o = new double[16];
        mul(a, b, o);
        return o;
    }

    /** Compose translation * rotation(quaternion xyzw) * scale. */
    public static void trs(double[] t, double[] q, double[] s, double[] out) {
        double x = q[0], y = q[1], z = q[2], w = q[3];
        double n = Math.sqrt(x * x + y * y + z * z + w * w);
        if (n > 0) { x /= n; y /= n; z /= n; w /= n; } else { x = y = z = 0; w = 1; }
        double xx = x * x, yy = y * y, zz = z * z, xy = x * y, xz = x * z, yz = y * z, wx = w * x, wy = w * y, wz = w * z;
        double m00 = 1 - 2 * (yy + zz), m01 = 2 * (xy - wz), m02 = 2 * (xz + wy);
        double m10 = 2 * (xy + wz), m11 = 1 - 2 * (xx + zz), m12 = 2 * (yz - wx);
        double m20 = 2 * (xz - wy), m21 = 2 * (yz + wx), m22 = 1 - 2 * (xx + yy);
        out[0] = m00 * s[0]; out[1] = m10 * s[0]; out[2] = m20 * s[0]; out[3] = 0;
        out[4] = m01 * s[1]; out[5] = m11 * s[1]; out[6] = m21 * s[1]; out[7] = 0;
        out[8] = m02 * s[2]; out[9] = m12 * s[2]; out[10] = m22 * s[2]; out[11] = 0;
        out[12] = t[0]; out[13] = t[1]; out[14] = t[2]; out[15] = 1;
    }

    public static double[] translate(double x, double y, double z) {
        double[] m = identity();
        m[12] = x; m[13] = y; m[14] = z;
        return m;
    }

    public static double[] scale(double s) {
        double[] m = identity();
        m[0] = m[5] = m[10] = s;
        return m;
    }

    /** R = Ry(yaw) * Rx(pitch) * Rz(roll), angles in degrees, right-handed rotations. */
    public static double[] rotation(double yawDeg, double pitchDeg, double rollDeg) {
        double cy = Math.cos(Math.toRadians(yawDeg)), sy = Math.sin(Math.toRadians(yawDeg));
        double cx = Math.cos(Math.toRadians(pitchDeg)), sx = Math.sin(Math.toRadians(pitchDeg));
        double cz = Math.cos(Math.toRadians(rollDeg)), sz = Math.sin(Math.toRadians(rollDeg));
        double[] ry = identity(); ry[0] = cy; ry[8] = sy; ry[2] = -sy; ry[10] = cy;
        double[] rx = identity(); rx[5] = cx; rx[9] = -sx; rx[6] = sx; rx[10] = cx;
        double[] rz = identity(); rz[0] = cz; rz[4] = -sz; rz[1] = sz; rz[5] = cz;
        return mul(mul(ry, rx), rz);
    }

    /** Inverse-transpose of the upper 3x3, written row-major into out[9]. */
    public static void normalMatrix(double[] m, float[] out) {
        double a = m[0], b = m[4], c = m[8];
        double d = m[1], e = m[5], f = m[9];
        double g = m[2], h = m[6], i = m[10];
        double c00 = e * i - f * h, c01 = -(d * i - f * g), c02 = d * h - e * g;
        double c10 = -(b * i - c * h), c11 = a * i - c * g, c12 = -(a * h - b * g);
        double c20 = b * f - c * e, c21 = -(a * f - c * d), c22 = a * e - b * d;
        double det = a * c00 + b * c01 + c * c02;
        double inv = Math.abs(det) < 1e-12 ? 1.0 : 1.0 / det;
        out[0] = (float) (c00 * inv); out[1] = (float) (c01 * inv); out[2] = (float) (c02 * inv);
        out[3] = (float) (c10 * inv); out[4] = (float) (c11 * inv); out[5] = (float) (c12 * inv);
        out[6] = (float) (c20 * inv); out[7] = (float) (c21 * inv); out[8] = (float) (c22 * inv);
    }
}
