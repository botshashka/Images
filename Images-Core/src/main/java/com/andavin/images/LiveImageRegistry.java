/*
 * MIT License
 *
 * Copyright (c) 2020 Mark
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.andavin.images;

import com.andavin.images.api.LiveImages;
import com.andavin.images.image.CustomImage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;

import java.awt.image.BufferedImage;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The {@link LiveImages} service: an owner and name to image map over the
 * same storage every other image lives in, minus the database.
 * <p>
 * Live images sit in the main image list so that visibility refreshes,
 * click handling and the BlueMap export all treat them exactly like a
 * placed image; the only difference is the {@link CustomImage#isLive()}
 * flag, which keeps them out of the database.
 * <p>
 * An owner's images are despawned when that owner disables. Nothing else
 * can be relied on to take them down: an owner that crashes, or that is
 * unloaded by a plugin manager, never gets to clean up after itself, and
 * the frames would otherwise hang in the world with no one repainting them.
 *
 * @since August 30, 2026
 */
public final class LiveImageRegistry implements LiveImages, Listener {

    private final Map<Plugin, Map<String, CustomImage>> byOwner = new HashMap<>();

    @Override
    public synchronized void create(Plugin owner, String name, Location location,
                                    BlockFace direction, BufferedImage image) {

        this.remove(owner, name);
        CustomImage created = new CustomImage(displayName(owner, name), location, direction, image);
        Images.addLiveImage(created);
        this.byOwner.computeIfAbsent(owner, plugin -> new HashMap<>()).put(name, created);
        for (Player player : Bukkit.getOnlinePlayers()) {
            created.refresh(player, player.getLocation());
        }
    }

    @Override
    public synchronized boolean repaint(Plugin owner, String name, BufferedImage image) {

        CustomImage existing = this.imagesOf(owner).get(name);
        if (existing == null) {
            return false;
        }

        existing.repaint(image);
        return true;
    }

    @Override
    public synchronized boolean remove(Plugin owner, String name) {

        Map<String, CustomImage> images = this.byOwner.get(owner);
        CustomImage existing = images == null ? null : images.remove(name);
        if (existing == null) {
            return false;
        }

        if (images.isEmpty()) {
            this.byOwner.remove(owner);
        }

        // Both halves are needed: removing takes it out of the list the
        // visibility sweep walks, and destroying despawns the frames of
        // everyone it is currently shown to. Without the second, the
        // frames stay on every client until they relog.
        Images.removeImage(existing);
        existing.destroy();
        return true;
    }

    @Override
    public synchronized boolean exists(Plugin owner, String name) {
        return this.imagesOf(owner).containsKey(name);
    }

    @Override
    public synchronized Set<String> names(Plugin owner) {
        return new HashSet<>(this.imagesOf(owner).keySet());
    }

    /**
     * Forget an image that was removed through some other path, such as
     * {@code /image remove} deleting it out from under its owner.
     * <p>
     * Without this the registry would go on answering that the name exists
     * and that a repaint succeeded, for an image nobody can see any more.
     *
     * @param image The image that has been removed.
     */
    synchronized void forget(CustomImage image) {

        for (Map<String, CustomImage> images : this.byOwner.values()) {

            if (images.values().remove(image)) {
                break;
            }
        }

        this.byOwner.values().removeIf(Map::isEmpty);
    }

    @EventHandler
    public synchronized void onPluginDisable(PluginDisableEvent event) {

        Map<String, CustomImage> images = this.byOwner.remove(event.getPlugin());
        if (images == null) {
            return;
        }

        for (CustomImage image : images.values()) {
            Images.removeImage(image);
            image.destroy();
        }
    }

    private Map<String, CustomImage> imagesOf(Plugin owner) {
        return this.byOwner.getOrDefault(owner, Collections.emptyMap());
    }

    /**
     * The name the image is stored under, which is what {@code /image list}
     * and the BlueMap export show. Scoping it to the owner here is what lets
     * two plugins use the same name for their own images.
     */
    private static String displayName(Plugin owner, String name) {
        return "live:" + owner.getName().toLowerCase(Locale.ROOT) + ':' + name;
    }
}
