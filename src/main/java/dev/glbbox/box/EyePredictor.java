package dev.glbbox.box;

/**
 * Reconstructs where a player's camera is on screen, from the sequence of movement packets the server received.
 *
 * <p>The vanilla client sends the player's position once per client tick (every 50 ms) and draws the camera
 * interpolated between the previous and the current tick position. The visible camera path is therefore the
 * polyline through the received positions, delayed by one tick: at client time T_j + 50 ms the camera is exactly
 * at position p_j. No velocity guess is needed as long as the display moment lies inside the interval of the
 * last two known positions, which it does by construction.
 *
 * <p>What the server does not know is when each packet really arrived (it processes packets once per server
 * tick, so processing times are quantised to 50 ms and bunch up). Packets are 50 ms apart in the client's
 * clock, so arrival times are reconstructed by fitting {@code A_i = t0 + 50ms * i} through the processing times
 * from below (processing never happens before arrival), per uninterrupted run of packets.
 *
 * <p>Thread-safe (called from the main thread and the render scheduler).
 */
public final class EyePredictor {
    public static final double PERIOD = 0.050;
    private static final int CAP = 16;
    private static final double RUN_BREAK = 0.16;
    /**
     * A packet is processed on average half a server tick after it arrived, so the reconstructed arrival grid
     * (anchored on processing times) is late by ~25 ms on average; the true offset is unobservable in steady state.
     */
    public static final double PHASE_BIAS = 0.025;

    private final double phaseBias;

    /** Predictor fed with tick-quantised processing times (adds the average phase bias). */
    public EyePredictor() {
        this(PHASE_BIAS);
    }

    /** @param phaseBias 0 when exact packet arrival times are available */
    public EyePredictor(double phaseBias) {
        this.phaseBias = phaseBias;
    }

    private final double[] t = new double[CAP];
    private final double[] x = new double[CAP], y = new double[CAP], z = new double[CAP];
    private int n;       // events in the current run (<= CAP), stored in a ring ending at head-1
    private int head;

    /** Records one processed movement packet: processing time in seconds and the eye position it reports. */
    public synchronized void add(double timeSec, double px, double py, double pz) {
        if (n > 0) {
            int last = (head - 1 + CAP) % CAP;
            if (timeSec - t[last] > RUN_BREAK) n = 0; // packets missing: the 50 ms grid is broken, start a new run
        }
        t[head] = timeSec;
        x[head] = px;
        y[head] = py;
        z[head] = pz;
        head = (head + 1) % CAP;
        n = Math.min(CAP, n + 1);
    }

    public synchronized void reset() {
        n = 0;
    }

    public synchronized boolean ready(double nowSec) {
        return n >= 3 && nowSec - t[(head - 1 + CAP) % CAP] < 0.25;
    }

    /**
     * @param nowSec  the moment the image is computed (same clock as {@link #add})
     * @param leadSec time from now until the image is visible to the player: render time + network round trip +
     *                (half a) display frame
     * @return the camera position the player will have when the image is shown, or null if there is too little data
     */
    public synchronized double[] predict(double nowSec, double leadSec) {
        if (n < 3 || nowSec - t[(head - 1 + CAP) % CAP] > 0.25) return null;
        int m = n;
        // arrival-time grid: A_i = t0 + PERIOD * i with t0 the lower envelope of (processing time - PERIOD * i)
        double t0 = Double.MAX_VALUE;
        for (int i = 0; i < m; i++) {
            double ti = t[(head - m + i + CAP) % CAP];
            t0 = Math.min(t0, ti - PERIOD * i);
        }
        double aLast = t0 + PERIOD * (m - 1);
        double phi = (nowSec + leadSec + phaseBias - aLast) / PERIOD; // 0..1 spans the segment p[m-2] -> p[m-1]
        // pick the segment containing phi (go back at most to the oldest pair), extrapolating with the last segment
        int seg = m - 2;
        while (phi < 0 && seg > 0) {
            phi += 1;
            seg--;
        }
        if (phi < 0) phi = 0;
        int a = (head - m + seg + CAP) % CAP, b = (head - m + seg + 1 + CAP) % CAP;
        double sinceLast = nowSec - t[(head - 1 + CAP) % CAP];
        if (phi > 1.0) phi = sinceLast > 0.11 ? 1.0 : Math.min(phi, 1.5); // packets stopped: settle at the last position
        return new double[]{
                x[a] + (x[b] - x[a]) * phi,
                y[a] + (y[b] - y[a]) * phi,
                z[a] + (z[b] - z[a]) * phi};
    }
}
