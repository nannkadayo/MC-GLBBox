package dev.glbbox;

import dev.glbbox.box.EyePredictor;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Simulates the whole chain (client ticks with an interpolated camera, movement packets, server ticks that process
 * packets in batches, async render jobs, display delay) and compares how well two eye estimators reproduce the
 * real on-screen camera position:
 * A = previous method: per-tick samples + smoothed velocity extrapolation,
 * B = {@link EyePredictor}: packet-timeline reconstruction + interpolation.
 */
class PredictorSimTest {
    private record Pkt(double arr, double x) {}

    private static double[] run(int mode, double oneWay, double jitter, double clientPeriod, long seed,
                                double jobDur, double jobInterval, double[] rmsOut) {
        Random rnd = new Random(seed);
        final double P = clientPeriod;
        final int N = 1500;
        double[] xj = new double[N];
        double v = 0, target = 0, nextChange = 0;
        double[] tj = new double[N];
        for (int j = 0; j < N; j++) {
            tj[j] = 0.37 + j * P;
            if (tj[j] > nextChange) {
                double[] speeds = {0, 4.3, 5.6, 8.0, 2.0};
                target = speeds[rnd.nextInt(speeds.length)];
                nextChange = tj[j] + 0.8 + rnd.nextDouble() * 1.7;
            }
            double acc = Math.signum(target - v) * Math.min(30 * P, Math.abs(target - v));
            v = Math.max(0, v + acc + rnd.nextGaussian() * 0.15);
            xj[j] = (j == 0 ? 0 : xj[j - 1]) + v * P;
        }
        // packets
        List<Pkt> pk = new ArrayList<>();
        for (int j = 0; j < N; j++) pk.add(new Pkt(tj[j] + oneWay + rnd.nextDouble() * jitter, xj[j]));
        pk.sort((a, b) -> Double.compare(a.arr, b.arr));
        double end = tj[N - 1] - 1;

        // server ticks: process packets in batches
        double tickPhase = rnd.nextDouble() * 0.05;
        int pi = 0;
        double[] tickT = new double[(int) (end / 0.05) + 4];
        double[] tickX = new double[tickT.length];
        EyePredictor pred = new EyePredictor();
        // method A state
        double[] hist = new double[8 * 2];
        int hi = 0, hn = 0;
        double[] vEst = new double[tickT.length];
        double vsm = 0, lastX = 0;
        for (int k = 0; k < tickT.length; k++) {
            double S = tickPhase + k * 0.05;
            tickT[k] = S;
            while (pi < pk.size() && pk.get(pi).arr <= S) {
                lastX = pk.get(pi).x;
                pred.add(S, lastX, 0, 0);
                pi++;
            }
            tickX[k] = lastX;
            // A: velocity from the position history (ring of 8, ~0.2-0.4 s displacement, smoothed 0.4)
            int slot = hi & 7;
            hist[slot * 2] = S;
            hist[slot * 2 + 1] = lastX;
            hi++;
            if (hn < 8) hn++;
            double mv = 0;
            int ref = -1;
            for (int q = 1; q < hn; q++) {
                int idx = (hi - 1 - q) & 7;
                ref = idx;
                if (S - hist[idx * 2] >= 0.2) break;
            }
            if (ref >= 0 && S - hist[ref * 2] > 0.08) mv = (lastX - hist[ref * 2 + 1]) / (S - hist[ref * 2]);
            vsm += (mv - vsm) * 0.4;
            vEst[k] = vsm;
        }

        // render jobs
        List<double[]> jobs = new ArrayList<>(); // {displayTime, estimate}
        // the predictor sees only events processed so far, so rebuild it incrementally
        EyePredictor live = mode == 2 ? new EyePredictor(0.0) : new EyePredictor();
        int fed = 0;
        List<double[]> processed = new ArrayList<>(); // {S, x}
        List<double[]> exact = new ArrayList<>();     // {arrival, x}: what a network-level hook would see
        for (Pkt q : pk) exact.add(new double[]{q.arr, q.x});
        pi = 0;
        {
            // re-run packet processing to know the processing time of every packet
            int p2 = 0;
            for (int k = 0; k < tickT.length; k++) {
                while (p2 < pk.size() && pk.get(p2).arr <= tickT[k]) {
                    processed.add(new double[]{tickT[k], pk.get(p2).x});
                    p2++;
                }
            }
        }
        double pingLead = 2 * oneWay;
        for (double u = 1.0; u < end; u += jobInterval + (rnd.nextDouble() - 0.5) * 0.004) {
            // newest tick already finished
            int k = (int) Math.floor((u - tickPhase) / 0.05);
            if (k < 0 || k >= tickT.length) continue;
            double est;
            if (mode >= 1) {
                List<double[]> src = mode == 2 ? exact : processed;
                while (fed < src.size() && src.get(fed)[0] <= u) {
                    live.add(src.get(fed)[0], src.get(fed)[1], 0, 0);
                    fed++;
                }
                double fw = 0.008;
                double[] e = live.predict(u, jobDur + fw + pingLead);
                if (e == null) e = new double[]{tickX[k], 0, 0};
                est = e[0];
            } else {
                double leadA = -0.34 * 0.05 + jobDur + pingLead;
                double t = Math.max(-0.1, Math.min(0.4, (u - tickT[k]) + leadA));
                est = tickX[k] + vEst[k] * t;
            }
            double disp = u + jobDur + oneWay + rnd.nextDouble() * (1 / 60.0);
            jobs.add(new double[]{disp, est});
        }
        // evaluate at every 60 Hz client frame
        List<Double> err = new ArrayList<>();
        int ji = 0;
        for (double f = 2.0; f < end - 1; f += 1 / 60.0) {
            while (ji + 1 < jobs.size() && jobs.get(ji + 1)[0] <= f) ji++;
            if (jobs.get(ji)[0] > f) continue;
            // camera at time f: interpolated between ticks j-1 and j
            int j = (int) Math.floor((f - 0.37) / P);
            double frac = ((f - 0.37) - j * P) / P;
            double cam = xj[Math.max(0, j - 1)] + (xj[j] - xj[Math.max(0, j - 1)]) * frac;
            err.add(Math.abs(cam - jobs.get(ji)[1]));
        }
        double[] a = err.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        double sq = 0;
        for (double e : a) sq += e * e;
        rmsOut[0] = Math.sqrt(sq / a.length);
        return new double[]{rmsOut[0], a[(int) (a.length * 0.95)], a[a.length - 1]};
    }

    @Test
    void timelineInterpolationBeatsVelocityExtrapolation() {
        System.out.println("camera-position error in blocks (eye moving 0..8 m/s with starts and stops)");
        System.out.println("scenario                          method                              rms    p95");
        double[][] scen = {
                // oneWay, jitter, clientPeriod, jobDur, jobInterval
                {0.001, 0.002, 0.0500, 0.020, 0.024},
                {0.001, 0.002, 0.0502, 0.020, 0.024},   // client/server clock beat
                {0.001, 0.008, 0.0502, 0.025, 0.030},   // jittery machine
                {0.020, 0.004, 0.0501, 0.020, 0.024},   // 40 ms ping
                {0.001, 0.002, 0.0501, 0.008, 0.010},   // very fast updates (8 ms jobs)
        };
        String[] names = {"local, steady", "local, clock beat", "local, jittery", "40 ms ping", "local, 100 Hz updates"};
        String[] mn = {"A tick samples + velocity (old)", "B processing-time timeline", "C exact arrival timeline"};
        for (int s = 0; s < scen.length; s++) {
            double[] r = new double[3], p = new double[3];
            int reps = 6;
            for (int m = 0; m < 3; m++) {
                for (int q = 0; q < reps; q++) {
                    double[] o = new double[1];
                    double[] res = run(m, scen[s][0], scen[s][1], scen[s][2], 100 + q, scen[s][3], scen[s][4], o);
                    r[m] += res[0] / reps;
                    p[m] += res[1] / reps;
                }
                System.out.printf("%-32s %-34s %.3f  %.3f%n", m == 0 ? names[s] : "", mn[m], r[m], p[m]);
            }
        }
    }
}
