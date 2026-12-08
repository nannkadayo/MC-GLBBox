package dev.glbbox.box;

import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import dev.glbbox.GlbBoxPlugin;

/** Keeps the display frames intact (no breaking, rotating or taking the maps) and cleans up viewers. */
public final class BoxListener implements Listener {
    private final GlbBoxPlugin plugin;

    public BoxListener(GlbBoxPlugin plugin) {
        this.plugin = plugin;
    }

    private static boolean ours(Entity e) {
        return (e instanceof ItemFrame || e instanceof org.bukkit.entity.ItemDisplay) && e.getPersistentDataContainer().has(BoxBuilder.keyBox, PersistentDataType.STRING);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteract(PlayerInteractEntityEvent e) {
        if (ours(e.getRightClicked())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onDamage(EntityDamageEvent e) {
        if (ours(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBreak(HangingBreakEvent e) {
        if (ours(e.getEntity())) e.setCancelled(true);
    }

    @EventHandler
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent e) {
        if (plugin.taps() != null) plugin.taps().attach(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        if (plugin.taps() != null) plugin.taps().detach(e.getPlayer().getUniqueId());
        for (BoxRuntime b : plugin.boxes().all()) b.removeViewer(e.getPlayer().getUniqueId());
    }
}
