package dev.glbbox.box;

import dev.glbbox.GlbBoxPlugin;
import dev.glbbox.glb.GlbLoader;
import dev.glbbox.glb.GlbModel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/** Loads GLB files from plugins/GLBBox/models and caches the parsed result (invalidated when the file changes). */
public final class ModelCache {
    private record Entry(long mtime, long size, CompletableFuture<GlbModel> future) {}

    private final GlbBoxPlugin plugin;
    private final Path dir;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    public ModelCache(GlbBoxPlugin plugin, Path dir) {
        this.plugin = plugin;
        this.dir = dir.toAbsolutePath().normalize();
    }

    public Path dir() {
        return dir;
    }

    /** Resolves a user-supplied file name safely inside the models folder. */
    public Path resolve(String name) throws IOException {
        if (name == null || name.isBlank()) throw new IOException("ファイル名が空です");
        String n = name.replace('\\', '/');
        if (n.contains("..")) throw new IOException("不正なファイル名です: " + name);
        Path p = dir.resolve(n).normalize();
        if (!p.startsWith(dir)) throw new IOException("models フォルダの外は指定できません: " + name);
        if (!Files.isRegularFile(p)) {
            for (String ext : new String[]{".glb", ".gltf"}) {
                Path q = dir.resolve(n + ext).normalize();
                if (q.startsWith(dir) && Files.isRegularFile(q)) return q;
            }
            throw new IOException("ファイルが見つかりません: models/" + name);
        }
        return p;
    }

    public CompletableFuture<GlbModel> load(String name) {
        final Path p;
        final long mtime, size;
        try {
            p = resolve(name);
            mtime = Files.getLastModifiedTime(p).toMillis();
            size = Files.size(p);
        } catch (IOException e) {
            return CompletableFuture.failedFuture(e);
        }
        String key = p.toString();
        Entry e = cache.get(key);
        if (e != null && e.mtime == mtime && e.size == size && !(e.future.isDone() && e.future.isCompletedExceptionally())) {
            return e.future;
        }
        int maxTex = plugin.cfg().maxTextureSize;
        CompletableFuture<GlbModel> f = CompletableFuture.supplyAsync(() -> {
            try {
                GlbModel m = GlbLoader.load(p, maxTex);
                for (String w : m.warnings) plugin.getLogger().warning("[" + p.getFileName() + "] " + w);
                return m;
            } catch (IOException | RuntimeException ex) {
                throw new RuntimeException(ex.getMessage() == null ? ex.toString() : ex.getMessage(), ex);
            }
        }, plugin.coordinators());
        cache.put(key, new Entry(mtime, size, f));
        return f;
    }

    public void invalidateAll() {
        cache.clear();
    }

    public List<String> list() {
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.walk(dir, 3)) {
            s.filter(Files::isRegularFile)
                    .filter(x -> {
                        String f = x.getFileName().toString().toLowerCase(Locale.ROOT);
                        return f.endsWith(".glb") || f.endsWith(".gltf");
                    })
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(x -> out.add(dir.relativize(x).toString().replace('\\', '/')));
        } catch (IOException ignored) {
        }
        return out;
    }
}
