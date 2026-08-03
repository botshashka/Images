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
package com.andavin.images.bluemap;

import com.andavin.images.Images;
import com.andavin.images.bluemap.BlueMapExporter.Settings;
import com.andavin.images.image.CustomImage;
import com.andavin.util.Logger;
import com.andavin.util.Scheduler;
import com.google.common.io.ByteStreams;
import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.BlueMapWorld;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Renders the placed images onto a BlueMap web map as actual textured
 * surfaces in the 3D view.
 * <p>
 * BlueMap renders worlds from their region files and the images are never
 * written to the world, so nothing about them can be picked up automatically.
 * Instead the images are exported as textures and geometry which a small
 * script, registered with the web app, draws into the scene.
 *
 * @since August 03, 2026
 * @author Andavin
 */
public final class BlueMapIntegration {

    static final String SCRIPT_NAME = "images3d.js";
    private static final String ASSET_PATH = "assets/images3d";
    private static final long TICKS_PER_SECOND = 20L;
    /**
     * Stands in for the hash of an image that cannot be read right now, which
     * in practice means its world has been unloaded. Using a fixed value keeps
     * it out of the export until the world comes back rather than failing the
     * whole cycle and freezing every other world along with it.
     */
    private static final long UNAVAILABLE = 0x5D_EA_DB_EE_FL;

    private static BlueMapIntegration instance;

    private byte[] script;
    private BukkitTask task;
    private volatile BlueMapAPI api;
    private volatile boolean installed, disabled;
    private volatile long lastSignature = Long.MIN_VALUE, exportedSignature = Long.MIN_VALUE;
    private final AtomicLong generation = new AtomicLong();
    private final AtomicBoolean exporting = new AtomicBoolean();
    private final Settings settings;
    private final long interval;
    private final Consumer<BlueMapAPI> onEnable = this::enabled;
    private final Consumer<BlueMapAPI> onDisable = api -> this.api = null;

    private BlueMapIntegration(Settings settings, long interval) {
        this.settings = settings;
        this.interval = interval;
    }

    /**
     * Enable the integration.
     * <p>
     * Only call this when BlueMap is actually installed; the classes of this
     * package reference the BlueMap API directly and cannot be loaded without
     * it on the class path.
     *
     * @param config The {@code bluemap} section of the plugin configuration.
     */
    public static void enable(ConfigurationSection config) {

        if (instance != null) {
            return;
        }

        Settings settings = new Settings(
                clamp(config, "resolution", 64, 8, 128),
                clamp(config, "cell-size", 512, 64, 8192),
                clamp(config, "page-size", 2048, 256, 4096),
                clamp(config, "view-distance", 512, 32, 8192),
                clamp(config, "max-loaded-pages", 12, 1, 64)
        );

        long interval = clamp(config, "refresh-interval", 30, 5, 3600);
        instance = new BlueMapIntegration(settings, interval);
        instance.start();
    }

    /**
     * Disable the integration and stop listening to BlueMap.
     */
    public static void disable() {

        if (instance != null) {

            instance.disabled = true;
            instance.api = null;
            if (instance.task != null) {
                instance.task.cancel();
            }

            BlueMapAPI.unregisterListener(instance.onEnable);
            BlueMapAPI.unregisterListener(instance.onDisable);
            instance = null;
        }
    }

    private void start() {

        try (InputStream in = Images.class.getResourceAsStream("/bluemap/" + SCRIPT_NAME)) {

            if (in == null) {
                Logger.severe("The BlueMap web app script is missing from the plugin jar");
                return;
            }

            this.script = ByteStreams.toByteArray(in);
        } catch (IOException e) {
            Logger.severe(e, "Failed to read the BlueMap web app script");
            return;
        }

        Logger.info("BlueMap detected. Images will be rendered on the web map...");
        BlueMapAPI.onEnable(this.onEnable);
        BlueMapAPI.onDisable(this.onDisable);
        this.task = Scheduler.repeatAsync(this::refresh, this.interval * TICKS_PER_SECOND,
                this.interval * TICKS_PER_SECOND);
    }

    private void enabled(BlueMapAPI api) {
        // BlueMap may have been reloaded, in which case the assets it was
        // serving are gone and the script has to be installed and everything
        // written again from scratch
        this.installed = false;
        this.generation.incrementAndGet();
        this.exportedSignature = Long.MIN_VALUE;
        this.api = api;
        this.install(api);
    }

    /**
     * Put the script where the web app can load it. Retried from the refresh
     * until it succeeds so that a web root that is momentarily unwritable does
     * not leave the integration exporting assets that nothing will ever read.
     *
     * @return Whether the script is in place.
     */
    private boolean install(BlueMapAPI api) {

        try {

            Path root = api.getWebApp().getWebRoot().resolve(ASSET_PATH);
            Files.createDirectories(root);
            Files.write(root.resolve(SCRIPT_NAME), this.script);
            api.getWebApp().registerScript(ASSET_PATH + '/' + SCRIPT_NAME);
            this.installed = true;
            return true;
        } catch (IOException e) {
            Logger.severe(e, "Failed to install the BlueMap web app script; retrying shortly");
            return false;
        }
    }

    /**
     * Export the images if any of them have changed since the last export.
     * <p>
     * Exporting thousands of images is not free, so it is only done once the
     * images have stopped changing; that way a bulk command that adds a few
     * hundred images at once results in a single export rather than one for
     * every image that it adds.
     */
    private void refresh() {

        BlueMapAPI api = this.api;
        if (api == null || this.disabled) {
            return;
        }

        // An export can easily outlast the interval, and Bukkit will happily
        // start the next run while it is going; two of them writing the same
        // assets at once would leave a mix of both on disk
        if (!this.exporting.compareAndSet(false, true)) {
            return;
        }

        try {

            if (!this.installed && !this.install(api)) {
                return;
            }

            List<CustomImage> images = Images.getMatchingImages(image -> true);
            long signature = signature(images);
            if (signature == this.exportedSignature) {
                this.lastSignature = signature;
                return;
            }

            if (signature != this.lastSignature) {
                this.lastSignature = signature; // Still changing; wait for it to settle
                return;
            }

            long generation = this.generation.get();
            Path root = api.getWebApp().getWebRoot().resolve(ASSET_PATH);
            long start = System.currentTimeMillis();
            int exported = new BlueMapExporter(root, this.script, this.settings)
                    .export(byWorld(images), maps(api, images), signature);
            if (generation == this.generation.get() && !this.disabled) {
                this.exportedSignature = signature;
            }

            Logger.info("Rendered {} images onto the BlueMap web map in {}ms",
                    exported, System.currentTimeMillis() - start);
        } catch (Throwable e) {
            // Never let this kill the repeating task; the next run will retry
            Logger.severe(e, "Failed to export images for BlueMap");
        } finally {
            this.exporting.set(false);
        }
    }

    private static Map<String, List<CustomImage>> byWorld(List<CustomImage> images) {

        Map<String, List<CustomImage>> byWorld = new LinkedHashMap<>();
        for (CustomImage image : images) {

            String name = worldName(image);
            if (name != null) {
                byWorld.computeIfAbsent(name, key -> new ArrayList<>()).add(image);
            }
        }

        return byWorld;
    }

    private static Map<String, List<String>> maps(BlueMapAPI api, List<CustomImage> images) {

        Map<String, List<String>> maps = new HashMap<>();
        for (CustomImage image : images) {

            String name = worldName(image);
            if (name == null || maps.containsKey(name)) {
                continue;
            }

            World world = Bukkit.getWorld(name);
            Optional<BlueMapWorld> blueMapWorld = world != null ?
                    api.getWorld(world) : Optional.empty();
            List<String> ids = new ArrayList<>(2);
            if (blueMapWorld.isPresent()) {

                for (BlueMapMap map : blueMapWorld.get().getMaps()) {
                    ids.add(map.getId());
                }
            }

            maps.put(name, ids);
        }

        return maps;
    }

    /**
     * The name of the world an image is in or {@code null} if it cannot be
     * read, which happens once the world has been unloaded.
     */
    private static String worldName(CustomImage image) {

        try {
            return image.getLocation().getWorld().getName();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * A value that changes whenever anything that is exported about any
     * image changes: where it is, how big it is, what it is called or how
     * many times it has been rendered.
     */
    private static long signature(List<CustomImage> images) {

        long signature = images.size();
        for (CustomImage image : images) {
            // Summed so that the order the images are stored in does not
            // matter, but mixed first so that a change to one field cannot
            // cancel out an equal and opposite change to another
            signature += mix(hash(image));
        }

        return signature;
    }

    private static long hash(CustomImage image) {

        try {

            Location location = image.getLocation();
            long hash = location.getWorld().getName().hashCode();
            hash = hash * 31 + location.getBlockX();
            hash = hash * 31 + location.getBlockY();
            hash = hash * 31 + location.getBlockZ();
            hash = hash * 31 + image.getDirection().ordinal();
            hash = hash * 31 + image.getFrameWidth();
            hash = hash * 31 + image.getFrameHeight();
            hash = hash * 31 + image.getRenderCount();
            return hash * 31 + image.getImageName().hashCode();
        } catch (RuntimeException e) {
            return UNAVAILABLE;
        }
    }

    /**
     * The SplitMix64 finalizer, which spreads a change to any single bit
     * across the whole value.
     */
    private static long mix(long value) {

        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }

    private static int clamp(ConfigurationSection config, String key, int def, int min, int max) {
        return Math.max(min, Math.min(max, config != null ? config.getInt(key, def) : def));
    }
}
