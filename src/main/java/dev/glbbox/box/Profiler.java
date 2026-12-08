package dev.glbbox.box;

import dev.glbbox.GlbBoxPlugin;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.scheduler.BukkitTask;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * "/glbbox profile [seconds]": a short measurement window that shows which part is the bottleneck (the render, the
 * connection, the client or the server's main thread). While it is not running every hook below returns at once.
 * The report goes to the server log (latest.log) and to whoever started it. Log lines are plain ASCII on purpose, so
 * that a Windows console with a legacy code page cannot garble them.
 */
public final class Profiler {
    private final GlbBoxPlugin plugin;
    public volatile boolean active;
    private final Object lock = new Object();

    private static final int RING = 16384;
    private final float[] jobMs = new float[RING];
    private final float[] flushMs = new float[RING];
    private final float[] tickGapMs = new float[RING];
    private int jobN, flushN, tickN;
    private long updates, bytes, jobs, queuePeak;
    private long inflightHolds, lagHolds;
    private double lagSum, lagMax, stallSum, stallMax;
    private long lagCnt, stallCnt;

    // baseline taken at the start
    private long startNanos, endNanos, procCpu0;
    private long gc0;
    private final Map<Long, Long> threadCpu0 = new HashMap<>();
    private BukkitTask task;
    private long lastTick;
    private CommandSender who;

    public Profiler(GlbBoxPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ hooks (cheap when inactive)

    public void job(double ms) {
        if (!active) return;
        synchronized (lock) { jobMs[jobN++ % RING] = (float) ms; jobs++; }
    }

    public void queued(int count, long byteCount, long inflightNow) {
        if (!active) return;
        synchronized (lock) { updates += count; bytes += byteCount; if (inflightNow > queuePeak) queuePeak = inflightNow; }
    }

    /** A packet / bundle handed to the channel has been written: how long that took. */
    public void flushed(long queuedAtNanos) {
        if (!active) return;
        float ms = (System.nanoTime() - queuedAtNanos) / 1e6f;
        synchronized (lock) { flushMs[flushN++ % RING] = ms; }
    }

    public void queue(long inflightNow) {
        if (!active) return;
        synchronized (lock) { if (inflightNow > queuePeak) queuePeak = inflightNow; }
    }

    public void inflightHold() {
        if (!active) return;
        synchronized (lock) { inflightHolds++; }
    }

    public void lagHold() {
        if (!active) return;
        synchronized (lock) { lagHolds++; }
    }

    public void lag(double ms) {
        if (!active) return;
        synchronized (lock) { lagSum += ms; lagCnt++; if (ms > lagMax) lagMax = ms; }
    }

    public void stall(double ms) {
        if (!active) return;
        synchronized (lock) { stallSum += ms; stallCnt++; if (ms > stallMax) stallMax = ms; }
    }

    // ------------------------------------------------------------------ run

    /** Starts a window of the given length. Returns an error text, or null when it started. */
    public synchronized String start(CommandSender sender, int seconds) {
        if (active) return "Already measuring. Use /glbbox profile stop to end it now.";
        synchronized (lock) {
            jobN = flushN = tickN = 0;
            updates = bytes = jobs = queuePeak = inflightHolds = lagHolds = 0;
            lagSum = lagMax = stallSum = stallMax = 0;
            lagCnt = stallCnt = 0;
        }
        who = sender;
        startNanos = System.nanoTime();
        endNanos = startNanos + seconds * 1_000_000_000L;
        lastTick = startNanos;
        procCpu0 = processCpuNanos();
        gc0 = gcMillis();
        threadCpu0.clear();
        ThreadMXBean tmx = ManagementFactory.getThreadMXBean();
        try {
            if (tmx.isThreadCpuTimeSupported()) {
                for (long id : tmx.getAllThreadIds()) {
                    long c = tmx.getThreadCpuTime(id);
                    if (c >= 0) threadCpu0.put(id, c);
                }
            }
        } catch (Throwable ignored) { }
        active = true;
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::onTick, 1L, 1L);
        log("started: measuring for " + seconds + " s. Move around the box now (cross a corner, walk); the report follows in the log.");
        return null;
    }

    private void onTick() {
        long now = System.nanoTime();
        synchronized (lock) { tickGapMs[tickN++ % RING] = (now - lastTick) / 1e6f; }
        lastTick = now;
        if (now >= endNanos) finish();
    }

    /** Ends the window now (from the command, or on its own when the time is up). */
    public synchronized void finish() {
        if (!active) return;
        active = false;
        long end = System.nanoTime();
        if (task != null) { task.cancel(); task = null; }
        List<String> out;
        try {
            out = report((end - startNanos) / 1e9);
        } catch (Throwable t) {
            out = List.of("report failed: " + t);
        }
        for (String l : out) log(l);
        if (who != null && !(who instanceof ConsoleCommandSender)) {
            for (String l : out) who.sendMessage("[profile] " + l);
        }
        who = null;
    }

    private void log(String m) {
        plugin.getLogger().info("[profile] " + m);
    }

    // ------------------------------------------------------------------ report

    private static double pct(float[] a, int n, double p) {
        int c = Math.min(n, a.length);
        if (c == 0) return 0;
        float[] b = Arrays.copyOf(a, c);
        Arrays.sort(b);
        return b[Math.min(c - 1, (int) (c * p))];
    }

    private static double avg(float[] a, int n) {
        int c = Math.min(n, a.length);
        if (c == 0) return 0;
        double s = 0;
        for (int i = 0; i < c; i++) s += a[i];
        return s / c;
    }

    private static double max(float[] a, int n) {
        int c = Math.min(n, a.length);
        double m = 0;
        for (int i = 0; i < c; i++) m = Math.max(m, a[i]);
        return m;
    }

    private static long processCpuNanos() {
        try {
            return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static long gcMillis() {
        long t = 0;
        for (var b : ManagementFactory.getGarbageCollectorMXBeans()) t += Math.max(0, b.getCollectionTime());
        return t;
    }

    private List<String> report(double sec) {
        List<String> l = new ArrayList<>();
        int cores = Runtime.getRuntime().availableProcessors();
        RenderConfig cfg = plugin.cfg();
        l.add(String.format(Locale.ROOT, "===== GLBBox profile: %.1f s, %d box(es) =====", sec, plugin.boxes().all().size()));
        int viewers = 0;
        for (BoxRuntime b : plugin.boxes().all()) {
            viewers += b.viewerCount();
            l.add("box " + b.data.name + ": " + b.data.sx + "x" + b.data.sy + "x" + b.data.sz + " density " + b.data.density
                    + " (x" + b.data.density * b.data.density + " maps per block face), maps " + b.data.mapCount()
                    + ", viewers " + b.viewerCount());
        }
        var gpuR = plugin.gpu();
        l.add("backend " + (gpuR != null ? "GPU (" + gpuR.deviceName() + ")" : "CPU") + ", fps " + cfg.fps
                + ", tile budget " + (cfg.tileBudget > 0 ? cfg.tileBudget + "/s" : "off") + ", bundle " + cfg.bundleUpdates
                + ", inflight limit " + (cfg.maxInflightKb > 0 ? cfg.maxInflightKb + " KB" : "off")
                + ", lag limit " + (cfg.clientLagLimit > 0 ? (int) cfg.clientLagLimit + " ms" : "off"));

        double jobAvg, jobP95, jobMax, fAvg, fP95, fMax, tAvg, tMax;
        long nJobs, nUpd, nBytes, peak, hi, hl;
        double lagAvg, lagMx, stAvg, stMx;
        int slowTicks = 0, nTicks;
        synchronized (lock) {
            jobAvg = avg(jobMs, jobN); jobP95 = pct(jobMs, jobN, 0.95); jobMax = max(jobMs, jobN);
            fAvg = avg(flushMs, flushN); fP95 = pct(flushMs, flushN, 0.95); fMax = max(flushMs, flushN);
            tAvg = avg(tickGapMs, tickN); tMax = max(tickGapMs, tickN);
            nTicks = Math.min(tickN, RING);
            for (int i = 0; i < nTicks; i++) if (tickGapMs[i] > 100) slowTicks++;
            nJobs = jobs; nUpd = updates; nBytes = bytes; peak = queuePeak; hi = inflightHolds; hl = lagHolds;
            lagAvg = lagCnt == 0 ? Double.NaN : lagSum / lagCnt; lagMx = lagMax;
            stAvg = stallCnt == 0 ? Double.NaN : stallSum / stallCnt; stMx = stallMax;
        }
        l.add(String.format(Locale.ROOT, "render: %d jobs (%.0f/s), job time avg %.1f  p95 %.1f  max %.1f ms",
                nJobs, nJobs / sec, jobAvg, jobP95, jobMax));
        l.add(String.format(Locale.ROOT, "sent: %d map updates (%.0f/s), %.1f MB (%.2f MB/s) before compression, avg %.1f KB each",
                nUpd, nUpd / sec, nBytes / 1048576.0, nBytes / 1048576.0 / sec, nUpd == 0 ? 0 : nBytes / 1024.0 / nUpd));
        l.add(String.format(Locale.ROOT, "connection: write time avg %.1f  p95 %.1f  max %.1f ms (packet handed to the channel until written); queued peak %d KB",
                fAvg, fP95, fMax, peak / 1024));
        double tickMs = Math.max(1, cfg.schedulerMs);
        l.add(String.format(Locale.ROOT, "held back: connection full %.1f s, client lagging %.1f s (of %.1f s; counted per %d ms scheduler tick)",
                hi * tickMs / 1000.0, hl * tickMs / 1000.0, sec, (int) tickMs));
        l.add(String.format(Locale.ROOT, "client as seen from the server: lag probe avg %s  max %.0f ms; gap between its tick packets avg %s  max %.0f ms (normal 50)",
                Double.isNaN(lagAvg) ? "n/a" : String.format(Locale.ROOT, "%.0f", lagAvg), lagMx,
                Double.isNaN(stAvg) ? "n/a" : String.format(Locale.ROOT, "%.0f", stAvg), stMx));
        l.add(String.format(Locale.ROOT, "server main thread: tick gap avg %.1f  max %.0f ms; %d of %d ticks over 100 ms",
                tAvg, tMax, slowTicks, nTicks));

        // JVM / OS
        long procCpu1 = processCpuNanos();
        double procPct = procCpu0 < 0 || procCpu1 < 0 ? Double.NaN : (procCpu1 - procCpu0) / (sec * 1e9) * 100.0;
        double sysLoad = Double.NaN;
        try { sysLoad = ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getCpuLoad() * 100.0; } catch (Throwable ignored) { }
        Runtime rt = Runtime.getRuntime();
        l.add(String.format(Locale.ROOT, "JVM: process CPU %s%% (100%% = one core, %d cores), machine CPU %s%%, GC time %d ms, heap %d / %d MB",
                Double.isNaN(procPct) ? "n/a" : String.format(Locale.ROOT, "%.0f", procPct), cores,
                Double.isNaN(sysLoad) || sysLoad < 0 ? "n/a" : String.format(Locale.ROOT, "%.0f", sysLoad),
                gcMillis() - gc0, (rt.totalMemory() - rt.freeMemory()) >> 20, rt.maxMemory() >> 20));

        // busiest threads
        double nettyMax = 0, mainPct = 0;
        List<String> top = new ArrayList<>();
        try {
            ThreadMXBean tmx = ManagementFactory.getThreadMXBean();
            record TC(String name, double pct) {}
            List<TC> all = new ArrayList<>();
            for (long id : tmx.getAllThreadIds()) {
                Long c0 = threadCpu0.get(id);
                if (c0 == null) continue;
                long c1 = tmx.getThreadCpuTime(id);
                if (c1 < 0) continue;
                ThreadInfo ti = tmx.getThreadInfo(id);
                if (ti == null) continue;
                double p = (c1 - c0) / (sec * 1e9) * 100.0;
                String n = ti.getThreadName();
                all.add(new TC(n, p));
                if (n.contains("Netty")) nettyMax = Math.max(nettyMax, p);
                if (n.equals("Server thread")) mainPct = p;
            }
            all.sort((a, b) -> Double.compare(b.pct, a.pct));
            for (int i = 0; i < all.size() && i < 8; i++) {
                if (all.get(i).pct < 2) break;
                top.add(String.format(Locale.ROOT, "%s %.0f%%", all.get(i).name, all.get(i).pct));
            }
        } catch (Throwable ignored) { }
        l.add("busiest threads (100% = one core): " + (top.isEmpty() ? "n/a" : String.join(", ", top)));

        // verdict
        List<String> why = new ArrayList<>();
        // (the queued peak is not used: the first full send of a face that just came into view is a one-off burst of many MB)
        if (fP95 > 150 || hi * tickMs / 1000.0 > sec * 0.1)
            why.add("CONNECTION: map data piles up on the way to the client (write time p95 " + (int) fP95 + " ms, queued peak " + peak / 1024 + " KB). "
                    + "Likely too much data for the single connection: fewer updates/s (opt tiles), lower density, or server.properties network-compression-threshold=-1.");
        if (nettyMax > 80)
            why.add("NETTY IO THREAD saturated (" + (int) nettyMax + "% of a core): compressing/encoding the packets is the limit. Try network-compression-threshold=-1.");
        if ((!Double.isNaN(lagAvg) && lagAvg > 80) || lagMx > 300 || stMx > 250 || hl * tickMs / 1000.0 > sec * 0.1)
            why.add("CLIENT: the game's main thread falls behind (lag probe avg " + (Double.isNaN(lagAvg) ? "n/a" : (int) lagAvg) + " ms, max " + (int) lagMx
                    + " ms). Each updated map rebuilds a 128x128 texture there; lower the density or the update rate.");
        if (tMax > 250 || slowTicks > Math.max(2, nTicks / 50) || mainPct > 85)
            why.add("SERVER MAIN THREAD is busy (tick gap max " + (int) tMax + " ms, thread CPU " + (int) mainPct + "%): not this plugin's render, check frame show/hide (opt hide) and other work.");
        double interval = 1000.0 / Math.max(1, cfg.fps);
        boolean throttled = cfg.tileBudget > 0 && nUpd / sec > cfg.tileBudget * 0.8; // the rate is held down on purpose (opt tiles)
        if (throttled) l.add("note: updates per second sit at the tile budget (" + cfg.tileBudget + "/s), so jobs run slower than the fps on purpose.");
        if (!throttled && (jobP95 > interval * 1.5 || jobAvg > 40))
            why.add("RENDER on the server is slow (job p95 " + (int) jobP95 + " ms vs " + (int) interval + " ms per frame): try the GPU backend, a lower density, or fewer viewers.");
        if (!Double.isNaN(procPct) && procPct > cores * 85)
            why.add("SERVER CPU is almost fully used (" + (int) procPct + "% of " + cores * 100 + "%).");
        if (why.isEmpty()) {
            l.add("verdict: nothing stands out on the server side (render, connection and main thread all keep up). "
                    + "If it still lags, the limit is on the client (GPU / driver / texture uploads), which the server cannot measure: compare with F3 on the client.");
        } else {
            for (String w : why) l.add("verdict: " + w);
        }
        l.add("note: these are server-side numbers; the client's own FPS is not visible from here. Run again while the problem is happening.");
        l.add("===== end of profile =====");
        return l;
    }
}
