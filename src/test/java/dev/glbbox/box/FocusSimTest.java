package dev.glbbox.box;

import dev.glbbox.render.FaceGeometry;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Walks a viewer around a 3 x 3 x 3 box (x9) with a dancing model and checks what focus does with its frames. */
class FocusSimTest {
    private static final int N = 3;
    private static final FaceGeometry[] GEO = FaceGeometry.create(3, 3, 3, N);
    private static final int[] BASE = FaceGeometry.faceBase(GEO);
    private static final Focus.Index IX = new Focus.Index(GEO, BASE);

    static boolean LOG = false;

    interface Path { double[] eye(double t); }

    /** The model: a figure that waves its arms about, always inside the box. */
    static double[][] model(double t) {
        double arm = 0.3 + 0.3 * Math.abs(Math.sin(t * 2.3));
        double lean = 0.25 * Math.sin(t * 1.1);
        return new double[][]{{1.5 - arm + lean, 0.2, 1.5 - 0.25}, {1.5 + arm + lean, 1.8, 1.5 + 0.25}};
    }

    static final class Result {
        int steps, changedSteps, builds, maxResent, resentTotal, conflicts, frontLenders;
        double fSum; int fCount, fMin = 99;
        @Override public String toString() {
            return String.format("steps=%d changed=%d plan-builds=%d maps-resent total=%d (per changed step %.0f, worst %d) F avg %.1f min %d conflicts=%d lenders-in-view=%d",
                    steps, changedSteps, builds, resentTotal, changedSteps == 0 ? 0.0 : (double) resentTotal / changedSteps, maxResent,
                    fCount == 0 ? 0.0 : fSum / fCount, fCount == 0 ? 0 : fMin, conflicts, frontLenders);
        }
    }

    static Result run(Path path, double seconds, int fMax, int reach) {
        Focus.Plan[] plans = new Focus.Plan[FaceGeometry.FACES];
        long[] keys = new long[FaceGeometry.FACES];
        long[] since = new long[FaceGeometry.FACES];
        int[] owner = new int[IX.total];
        Arrays.fill(owner, -1);
        byte[][] sent = new byte[IX.total][]; // header each frame currently carries (what the client holds)
        Result r = new Result();
        for (double t = 0; t < seconds; t += 1.0 / 30) {
            double[] eye = path.eye(t);
            double[][] bb = model(t);
            Focus.Plan[] before = plans.clone();
            boolean ch = Focus.update(IX, N, eye, null, bb[0], bb[1], null, 0, fMax, 1.3, 0, reach, plans, keys, since, 1000 + (long) (t * 1000), owner);
            r.steps++;
            if (ch) r.changedSteps++;
            int resent = 0;
            boolean[] now = new boolean[IX.total];
            for (int f = 0; f < FaceGeometry.FACES; f++) {
                if (plans[f] != before[f] && plans[f] != null) {
                    r.builds++;
                    if (LOG) System.out.printf("  t=%.2f %s -> %s%n", t, before[f] == null ? "none" : before[f].text(), plans[f].text());
                }
                Focus.Plan p = plans[f];
                if (p == null) continue;
                r.fSum += p.f; r.fCount++; r.fMin = Math.min(r.fMin, p.f);
                for (int i = 0; i < p.host.length; i++) {
                    int h = p.host[i];
                    if (now[h]) r.conflicts++;
                    now[h] = true;
                    if (IX.faceOf[h] != f && Focus.front(GEO[IX.faceOf[h]], eye)) r.frontLenders++;
                    if (sent[h] == null || !Arrays.equals(sent[h], p.header[i])) { resent++; sent[h] = p.header[i]; }
                }
            }
            for (int h = 0; h < IX.total; h++) if (!now[h] && sent[h] != null) { sent[h] = null; resent++; } // blanked
            r.resentTotal += resent;
            r.maxResent = Math.max(r.maxResent, resent);
        }
        return r;
    }

    @Test
    void standingAtTheCorner() {
        // just outside the south-east corner, swaying a little as one does when standing still
        Result r = run(t -> new double[]{3.3 + 0.1 * Math.sin(t * 1.7), 1.6, 3.3 + 0.1 * Math.cos(t * 1.3)}, 10, 31, 4);
        System.out.println("corner, swaying: " + r);
        assertTrue(r.conflicts == 0 && r.frontLenders == 0, r.toString());
        // the dancing model must not make the grid flip back and forth (each flip resends every map of the face: pieces of two grids)
        assertTrue(r.builds <= 40, r.toString()); // frames follow the view too (a new plan at most every 0.6 s for that alone)
    }

    @Test
    void walkingAroundTheCorner() {
        Result r = run(t -> {
            double u = Math.min(1.0, t / 10.0);
            return u < 0.5 ? new double[]{1.5 + 2.0 * u * 2, 1.6, 5.5 - 2.2 * u * 2} : new double[]{3.5 + 2.0 * (u - 0.5) * 2, 1.6, 3.3 - 1.8 * (u - 0.5) * 2};
        }, 10, 31, 4);
        System.out.println("walking round the corner: " + r);
        assertTrue(r.conflicts == 0 && r.frontLenders == 0, r.toString());
    }

    @Test
    void closeToAFaceNotMoving() {
        Result r = run(t -> new double[]{1.5, 1.6, 3.3}, 10, 31, 4);
        System.out.println("at the face, still: " + r);
        assertTrue(r.conflicts == 0 && r.frontLenders == 0, r.toString());
    }

    @Test
    void walkingTowardsTheFace() {
        Result r = run(t -> new double[]{1.5, 1.6, 9.0 - 0.7 * t}, 10, 31, 4);
        System.out.println("walking up to the face: " + r);
        assertTrue(r.conflicts == 0 && r.frontLenders == 0, r.toString());
    }

    @Test
    void loweringTheMaximumTakesEffect() {
        Focus.Plan[] plans = new Focus.Plan[FaceGeometry.FACES];
        long[] keys = new long[FaceGeometry.FACES], since = new long[FaceGeometry.FACES];
        int[] owner = new int[IX.total];
        Arrays.fill(owner, -1);
        double[] eye = {1.5, 1.6, 3.3};
        double[][] bb = model(0);
        Focus.update(IX, N, eye, null, bb[0], bb[1], null, 0, 31, 0, 0, 4, plans, keys, since, 1000, owner);
        int before = plans[1].f;
        Focus.update(IX, N, eye, null, bb[0], bb[1], null, 0, 6, 0, 0, 4, plans, keys, since, 1100, owner);
        assertTrue(before > 6 && plans[1] != null && plans[1].f <= 6, "F " + before + " -> " + (plans[1] == null ? "none" : plans[1].f));
        Focus.update(IX, N, eye, null, bb[0], bb[1], null, 0, 31, 0, 0, 4, plans, keys, since, 1200, owner); // raising it again: a much finer grid, at once
        assertTrue(plans[1].f > 6);
    }

    @Test
    void theBoxsOwnLookIsKeptNotExceeded() {
        // x4 box (N = 2 maps per block): from 1.5 blocks on, the picture on screen stays as fine as the box's own at 1.5 blocks
        Focus.Plan[] plans = new Focus.Plan[FaceGeometry.FACES];
        long[] keys = new long[FaceGeometry.FACES], since = new long[FaceGeometry.FACES];
        int[] owner = new int[IX.total];
        Arrays.fill(owner, -1);
        StringBuilder log = new StringBuilder();
        for (double h = 3.0; h >= 0.2; h -= 0.1) {
            double[] eye = {1.5, 1.6, 3.0 + h};
            double[][] bb = model(0);
            Focus.update(IX, N, eye, null, bb[0], bb[1], null, 0, 31, 0, 1.5, 4, plans, keys, since, 1000 + (long) ((3.0 - h) * 10000), owner);
            int want = (int) Math.ceil(N * 1.5 / h);
            if (h >= 1.5) assertTrue(plans[1] == null, "a plan at " + h + " blocks");
            else if (plans[1] != null) assertTrue(plans[1].f <= want * 13 / 10 + 1, "F " + plans[1].f + " at " + h + " (box look needs " + want + ")");
            log.append(String.format("h=%.1f F=%s ", h, plans[1] == null ? "-" : plans[1].f));
        }
        if (LOG) System.out.println("    REFDIST " + log);
    }

    @Test
    void movingAwayLeavesNoMoreThanTheScreenCanShow() {
        Focus.Plan[] plans = new Focus.Plan[FaceGeometry.FACES];
        long[] keys = new long[FaceGeometry.FACES], since = new long[FaceGeometry.FACES];
        int[] owner = new int[IX.total];
        Arrays.fill(owner, -1);
        StringBuilder log = new StringBuilder();
        int builds = 0, worstOver = 0, noPlanSteps = 0, flips = 0;
        boolean had = false, everHad = false;
        for (double t = 0; t < 8; t += 1.0 / 30) {
            double h = 0.3 + 0.9 * t;                       // walking away from the face at ~1 block/s (and a little sprint later)
            double[] eye = {1.5, 1.6, 3.0 + h};
            double[][] bb = model(t);
            Focus.Plan before = plans[1];
            Focus.update(IX, N, eye, null, bb[0], bb[1], null, 0, 31, 1.0, 0, 4, plans, keys, since, 1000 + (long) (t * 1000), owner);
            if (plans[1] != before && plans[1] != null) builds++;
            if (everHad && !had && plans[1] != null) flips++;
            had = plans[1] != null;
            everHad |= had;
            if (plans[1] != null) {
                int need = (int) Math.ceil(Focus.SCREEN_MAPS / h);
                worstOver = Math.max(worstOver, plans[1].f - need);
                assertTrue(plans[1].f <= Math.min(31, need) * 13 / 10 + 1, "F " + plans[1].f + " at " + h + " blocks (needs " + need + ")");
            } else noPlanSteps++;
            if ((int) (t * 30) % 20 == 0) log.append(String.format("h=%.1f F=%s; ", h, plans[1] == null ? "-" : "" + plans[1].f));
        }
        System.out.println("AWAY builds " + builds + ", plan gone and back " + flips + " times, worst excess " + worstOver + ": " + log);
        assertTrue(flips == 0, "the plan flickered off and on " + flips + " times");
    }

    /** The figure itself (thin: torso, head, two arms out as far as the box says) instead of the box around its pose. */
    static float[] figure(double t, int[] count) {
        double[][] bb = model(t);
        double cx = (bb[0][0] + bb[1][0]) / 2, z0 = bb[0][2], z1 = bb[1][2];
        double[][] boxes = {
                {cx - 0.2, 0.2, z0, cx + 0.2, 1.4, z1},                   // legs and torso
                {cx - 0.15, 1.4, z0, cx + 0.15, 1.8, z1},                 // head
                {bb[0][0], 1.25, z0, cx - 0.2, 1.35, z1},                 // one arm out
                {cx + 0.2, 1.25, z0, bb[1][0], 1.35, z1}};                // the other
        float[] out = new float[boxes.length * 8 * 3];
        int n = 0;
        for (double[] b : boxes) for (int m = 0; m < 8; m++) {
            out[n++] = (float) ((m & 1) == 0 ? b[0] : b[3]);
            out[n++] = (float) ((m & 2) == 0 ? b[1] : b[4]);
            out[n++] = (float) ((m & 4) == 0 ? b[2] : b[5]);
        }
        count[0] = boxes.length * 8;
        return out;
    }

    @Test
    void theFigureNotItsBoxDecidesTheWindow() {
        for (double h : new double[]{0.3, 0.5, 0.8, 1.2}) {
            int[] f = new int[2];
            for (int mode = 0; mode < 2; mode++) {
                Focus.Plan[] plans = new Focus.Plan[FaceGeometry.FACES];
                long[] keys = new long[6], since = new long[6];
                int[] owner = new int[IX.total];
                Arrays.fill(owner, -1);
                double[] eye = {1.5, 1.6, 3.0 + h};
                double[][] bb = model(0.4);
                int[] cnt = new int[1];
                float[] pts = figure(0.4, cnt);
                Focus.update(IX, N, eye, null, bb[0], bb[1], mode == 1 ? pts : null, cnt[0], 31, 1.0, 0, 4, plans, keys, since, 1000, owner);
                f[mode] = plans[1] == null ? 0 : plans[1].f;
            }
            System.out.println("TIGHT h=" + h + ": F with the box " + f[0] + ", with the figure " + f[1]);
            assertTrue(f[1] >= f[0], "h=" + h);
        }
    }
}
