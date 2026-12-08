package dev.glbbox;

import dev.glbbox.box.BoxBuilder;
import dev.glbbox.box.BoxListener;
import dev.glbbox.box.BoxManager;
import dev.glbbox.box.FastMapSender;
import dev.glbbox.box.ModelCache;
import dev.glbbox.box.RenderConfig;
import dev.glbbox.command.GlbBoxCommand;
import dev.glbbox.render.FaceGeometry;
import dev.glbbox.render.Palette;
import dev.glbbox.sample.SampleGlb;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicInteger;

public final class GlbBoxPlugin extends JavaPlugin {
    private RenderConfig cfg;
    private Palette palette;
    private ForkJoinPool workers;
    private ExecutorService coordinators;
    private FastMapSender fastSender;
    private dev.glbbox.box.MotionTaps taps;
    private ModelCache models;
    private BoxManager boxes;
    private final dev.glbbox.box.Profiler profiler = new dev.glbbox.box.Profiler(this);
    private BukkitTask ticker;
    private BukkitTask saver;
    private java.util.concurrent.ScheduledExecutorService sched;
    private volatile dev.glbbox.gpu.GpuRenderer gpu;
    private volatile String gpuNote = "";

    /** The active GPU renderer, or null while the CPU renderer is in use. */
    public dev.glbbox.gpu.GpuRenderer gpu() { return gpu; }

    /** Last reason the GPU was not used ("" if none). */
    public String gpuNote() { return gpuNote; }

    /**
     * Switches the tile renderer. @return null on success, otherwise why the GPU could not be used (CPU stays active).
     */
    public synchronized String setBackend(boolean useGpu) {
        if (!useGpu) {
            dev.glbbox.gpu.GpuRenderer g = gpu;
            gpu = null;
            if (g != null) g.close();
            cfg.backend = "cpu";
            gpuNote = "";
            if (boxes != null) for (var b : boxes.all()) b.markDirty();
            return null;
        }
        if (gpu != null) return null;
        try {
            gpu = dev.glbbox.gpu.GpuRenderer.create();
            cfg.backend = "gpu";
            gpuNote = "";
            getLogger().info("GPU renderer enabled: " + gpu.deviceName() + " (" + gpu.deviceMemory() / (1024 * 1024) + " MB)");
            if (boxes != null) for (var b : boxes.all()) b.markDirty();
            return null;
        } catch (Throwable t) {
            gpu = null;
            cfg.backend = "cpu";
            gpuNote = String.valueOf(t.getMessage() != null ? t.getMessage() : t);
            getLogger().warning("GPU renderer unavailable, staying on the CPU: " + gpuNote);
            return gpuNote;
        }
    }

    /** Remembers the renderer chosen with /glbbox render in config.yml, so it is used again after a restart. */
    public void saveBackendChoice(String backend) {
        getConfig().set("render.backend", backend);
        saveConfig();
    }

    /** Called when the GPU path throws at render time: log once and fall back to the CPU for everything. */
    public void gpuFailed(Throwable t) {
        synchronized (this) {
            if (gpu == null) return;
            getLogger().warning("GPU rendering failed, switching back to the CPU: " + t);
            dev.glbbox.gpu.GpuRenderer g = gpu;
            gpu = null;
            cfg.backend = "cpu";
            gpuNote = "render error: " + t;
            try { g.close(); } catch (Throwable ignored) { }
        }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        BoxBuilder.keyBox = new NamespacedKey(this, "box");
        BoxBuilder.keyTile = new NamespacedKey(this, "tile");

        loadSettings();
        long t0 = System.nanoTime();
        palette = new Palette(cfg.paletteMaxBase);
        getLogger().info("Map palette ready (" + (System.nanoTime() - t0) / 1_000_000 + " ms)");

        fastSender = FastMapSender.create();
        if (fastSender != null && !fastSender.selfTest()) fastSender = null;
        if (fastSender != null) getLogger().info(fastSender.enableFrameItems()
                ? "Per-viewer frame items available (opt hidemode item)." : "Per-viewer frame items unavailable on this server (opt hidemode item disabled).");
        if (fastSender != null) getLogger().info(fastSender.bundleAvailable()
                ? "Bundled map updates available (opt bundle on)." : "Bundled map updates unavailable on this server (opt bundle disabled).");
        getLogger().info(fastSender != null
                ? "Direct map packets enabled (changed-rectangle updates, async sending)."
                : "Direct map packets unavailable on this server; using Player#sendMap fallback.");

        if ("gpu".equals(cfg.backend)) {
            cfg.backend = "cpu";
            setBackend(true); // falls back to the CPU (with a log line) if OpenCL is not usable
        }

        taps = dev.glbbox.box.MotionTaps.create(getLogger());
        if (taps != null) {
            int ok = 0;
            for (var pl : Bukkit.getOnlinePlayers()) if (taps.attach(pl)) ok++;
            getLogger().info("Packet-arrival tap enabled (exact camera timeline). Attached to " + ok + " online player(s).");
        }

        Path modelDir = getDataFolder().toPath().resolve("models");
        try {
            Files.createDirectories(modelDir);
            boolean any;
            try (var s = Files.list(modelDir)) { any = s.findAny().isPresent(); }
            if (!any) Files.write(modelDir.resolve("sample_cube.glb"), SampleGlb.cubeAndMoon());
        } catch (IOException e) {
            getLogger().warning("Could not prepare models folder: " + e);
        }
        models = new ModelCache(this, modelDir);
        boxes = new BoxManager(this);
        boxes.load();

        getServer().getPluginManager().registerEvents(new BoxListener(this), this);
        GlbBoxCommand cmd = new GlbBoxCommand(this);
        PluginCommand pc = getCommand("glbbox");
        if (pc != null) {
            pc.setExecutor(cmd);
            pc.setTabCompleter(cmd);
        }
        ticker = Bukkit.getScheduler().runTaskTimer(this, () -> boxes.tick(System.nanoTime()), 1L, 1L);
        sched = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "GLBBox-sched");
            t.setDaemon(true);
            return t;
        });
        sched.scheduleAtFixedRate(() -> {
            try {
                boxes.fastTick(System.nanoTime());
            } catch (Throwable t) {
                getLogger().warning("render scheduler: " + t);
            }
        }, 100_000, Math.max(1, cfg.schedulerMs) * 1000L, java.util.concurrent.TimeUnit.MICROSECONDS);
        saver = Bukkit.getScheduler().runTaskTimer(this, () -> boxes.saveIfRequested(), 600L, 600L);
        getLogger().info("GLBBox enabled: " + boxes.all().size() + " box(es), " + cfg.threads + " render thread(s).");
    }

    @Override
    public void onDisable() {
        profiler.active = false;
        if (ticker != null) ticker.cancel();
        if (saver != null) saver.cancel();
        if (sched != null) sched.shutdownNow();
        if (boxes != null) boxes.shutdown();
        if (workers != null) workers.shutdownNow();
        if (coordinators != null) coordinators.shutdownNow();
        dev.glbbox.gpu.GpuRenderer g = gpu;
        gpu = null;
        if (g != null) g.close();
    }

    /** (Re)reads config.yml and rebuilds the thread pools if the thread count changed. */
    public void loadSettings() {
        reloadConfig();
        cfg = RenderConfig.from(getConfig());
        if (gpu != null) cfg.backend = "gpu"; // a backend switched with /glbbox render survives /glbbox reload
        FaceGeometry.setPlaneOffset(cfg.planeOffset);
        for (int i = 0; i < 6; i++) FaceGeometry.setOrientation(i, cfg.orientation[i][0], cfg.orientation[i][1] == 1);
        if (boxes != null) for (var b : boxes.all()) b.refreshGeometry();
        if (workers == null || workers.getParallelism() != cfg.threads) {
            if (workers != null) workers.shutdown();
            AtomicInteger n = new AtomicInteger();
            workers = new ForkJoinPool(cfg.threads, pool -> {
                var t = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
                t.setName("GLBBox-render-" + n.incrementAndGet());
                t.setDaemon(true);
                t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2)); // leave CPU to the game client
                return t;
            }, null, false);
        }
        if (coordinators == null) {
            AtomicInteger n = new AtomicInteger();
            coordinators = Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "GLBBox-job-" + n.incrementAndGet());
                t.setDaemon(true);
                t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                return t;
            });
        }
    }

    public void runSync(Runnable r) {
        if (!isEnabled()) return;
        if (Bukkit.isPrimaryThread()) r.run();
        else Bukkit.getScheduler().runTask(this, r);
    }

    public void runAsync(Runnable r) {
        if (coordinators != null && !coordinators.isShutdown()) coordinators.execute(r);
    }

    public RenderConfig cfg() { return cfg; }
    public Palette palette() { return palette; }
    public ForkJoinPool workers() { return workers; }
    public ExecutorService coordinators() { return coordinators; }
    public FastMapSender fastSender() { return fastSender; }
    public dev.glbbox.box.MotionTaps taps() { return taps; }
    public ModelCache models() { return models; }
    public BoxManager boxes() { return boxes; }
    public dev.glbbox.box.Profiler profiler() { return profiler; }
}
