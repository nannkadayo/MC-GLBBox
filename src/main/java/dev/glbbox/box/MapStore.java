package dev.glbbox.box;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;

import java.util.ArrayList;
import java.util.UUID;

/**
 * The 54 map views of a box. Each view carries one contextual renderer that always reports what we believe
 * the given player's client currently shows, so vanilla's own map refresh never contradicts our packets.
 */
public final class MapStore {
    private static final byte[] ZERO = new byte[128 * 128];

    private final BoxRuntime box;
    private MapView[] views = new MapView[0];

    public MapStore(BoxRuntime box) {
        this.box = box;
    }

    /** Set when a previously assigned map no longer exists and was replaced (frames must be re-linked). */
    public boolean replacedExisting;

    /** Resolves (or creates) every map and installs the renderer. @return true if new maps had to be created. */
    public boolean attach(World world) {
        boolean created = false;
        BoxData d = box.data;
        views = new MapView[d.mapIds.length];
        for (int i = 0; i < d.mapIds.length; i++) {
            MapView v = d.mapIds[i] >= 0 ? Bukkit.getMap(d.mapIds[i]) : null;
            if (v == null) {
                if (d.mapIds[i] >= 0) replacedExisting = true;
                v = Bukkit.createMap(world);
                d.mapIds[i] = v.getId();
                created = true;
            }
            for (MapRenderer r : new ArrayList<>(v.getRenderers())) v.removeRenderer(r);
            v.addRenderer(new PlayerRenderer(i));
            v.setScale(MapView.Scale.CLOSEST);
            v.setTrackingPosition(false);
            v.setUnlimitedTracking(false);
            v.setLocked(true);
            views[i] = v;
        }
        return created;
    }

    public MapView view(int idx) {
        return views[idx];
    }

    public ItemStack item(int idx) {
        return BoxBuilder.mapItem(views[idx]);
    }

    /** Fallback path: pushes the full tile through the Bukkit API (main thread only). */
    public void sendFull(Player p, int idx, byte[] data) {
        if (views[idx] != null) p.sendMap(views[idx]);
    }

    private final class PlayerRenderer extends MapRenderer {
        private final int idx;

        PlayerRenderer(int idx) {
            super(true);
            this.idx = idx;
        }

        @Override
        public void render(MapView map, MapCanvas canvas, Player player) {
            UUID id = player.getUniqueId();
            BoxRuntime.ViewerState vs = box.viewerState(id);
            byte[] b = vs == null ? null : vs.lastSent[idx];
            if (b == null) b = ZERO;
            for (int y = 0; y < 128; y++) {
                int row = y * 128;
                for (int x = 0; x < 128; x++) canvas.setPixel(x, y, b[row + x]);
            }
            // x4 upscale mode: whatever the picture is, the first 8 pixels tell the resource pack's shader where this map goes
            byte[] ctl = box.controlFor(vs, idx);
            if (ctl != null) for (int k = 0; k < ctl.length; k++) canvas.setPixel(k, 0, ctl[k]);
            if (vs != null) { // debug (opt lodtrace): check what vanilla's refresh puts on the client
                byte[] composed = b.clone();
                if (ctl != null) System.arraycopy(ctl, 0, composed, 0, ctl.length);
                box.traceRendered(vs, idx, composed, vs.lastSent[idx], ctl);
            }
        }
    }
}
