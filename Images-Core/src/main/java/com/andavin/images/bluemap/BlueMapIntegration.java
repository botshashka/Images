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
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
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
    /** How long {@link #disable()} waits for an export already under way to finish. */
    private static final long DRAIN_MILLIS = 5000L;

    private static BlueMapIntegration instance;

    private byte[] script;
    private BukkitTask task;
    /**
     * The API handle and the generation it belongs to, replaced together so
     * that a reload landing mid-export cannot be mistaken for the same one.
     */
    private volatile Session session;
    private volatile boolean disabled;
    private BlueMapExporter exporter;
    private Path exporterRoot;
    private long exporterGeneration = Long.MIN_VALUE;
    private final AtomicBoolean exporting = new AtomicBoolean();
    private final Settings settings;
    private final long interval;
    private final Consumer<BlueMapAPI> onEnable = this::enabled;
    private final Consumer<BlueMapAPI> onDisable = api -> this.session = null;

    private BlueMapIntegration(Settings settings, long interval) {
        this.settings = settings;
        this.interval = interval;
    }

    /**
     * One run of BlueMap: its API handle, whether the script has been put in
     * place for it, and a number that tells it apart from the run before.
     */
    private static final class Session {

        private final BlueMapAPI api;
        private final long generation;
        private volatile boolean installed;

        Session(BlueMapAPI api, long generation) {
            this.api = api;
            this.generation = generation;
        }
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
            instance.session = null;
            if (instance.task != null) {
                instance.task.cancel();
            }

            BlueMapAPI.unregisterListener(instance.onEnable);
            BlueMapAPI.unregisterListener(instance.onDisable);
            // Cancelling the task does not interrupt a run already under way,
            // and letting a second integration start while the first is still
            // writing would have the two of them exporting the same assets
            instance.drain();
            instance = null;
        }
    }

    /**
     * Wait, briefly, for an export already under way to finish.
     */
    private void drain() {

        long deadline = System.currentTimeMillis() + DRAIN_MILLIS;
        while (this.exporting.get() && System.currentTimeMillis() < deadline) {

            try {
                Thread.sleep(25L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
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
        Session previous = this.session;
        Session current = new Session(api, previous == null ? 0 : previous.generation + 1);
        this.session = current;
        // Only ever from inside this consumer: BlueMap does not support
        // registering a script at any other time, and doing it from the
        // refresh would write assets that no page ever loads
        this.install(current);
    }

    /**
     * Put the script where the web app can load it. Retried from the refresh
     * until it succeeds so that a web root that is momentarily unwritable does
     * not leave the integration exporting assets that nothing will ever read.
     *
     * @return Whether the script is in place.
     */
    private void install(Session session) {

        try {

            Path root = session.api.getWebApp().getWebRoot().resolve(ASSET_PATH);
            Files.createDirectories(root);
            Files.write(root.resolve(SCRIPT_NAME), this.script);
            session.api.getWebApp().registerScript(ASSET_PATH + '/' + SCRIPT_NAME);
            session.installed = true;
        } catch (IOException e) {
            // Registering the script is only supported from inside the enable
            // consumer, so there is nothing useful to retry from the refresh:
            // exporting assets no page will load would only look like success
            Logger.severe(e, "Failed to install the BlueMap web app script, so images will not "
                    + "be drawn on the web map. Fix the web root and run /bluemap reload");
        }
    }

    /**
     * Export whatever has changed since the last pass.
     * <p>
     * The exporter decides that per cell of the world, so this runs on every
     * interval and costs a hash per cell when nothing has moved. Deciding it
     * for the server as a whole is what used to starve the export outright on
     * a map holding an image that repaints faster than the interval.
     */
    private void refresh() {

        Session session = this.session;
        if (session == null || this.disabled || !session.installed) {
            return;
        }

        // An export can easily outlast the interval, and Bukkit will happily
        // start the next run while it is going; two of them writing the same
        // assets at once would leave a mix of both on disk
        if (!this.exporting.compareAndSet(false, true)) {
            return;
        }

        try {

            Path root = session.api.getWebApp().getWebRoot().resolve(ASSET_PATH);
            if (this.exporter == null || !root.equals(this.exporterRoot)
                    || session.generation != this.exporterGeneration) {
                // A reload throws the whole web root away, so nothing this
                // exporter believes it wrote is there any more
                this.exporter = new BlueMapExporter(root, this.settings);
                this.exporterRoot = root;
                this.exporterGeneration = session.generation;
            }

            List<CustomImage> images = Images.getMatchingImages(image -> true);
            Map<String, List<String>> maps = maps(session.api, images);
            long start = System.currentTimeMillis();
            int exported = this.exporter.export(byWorld(images), maps);
            if (exported > 0) {
                Logger.info("Rendered {} images onto the BlueMap web map in {}ms",
                        exported, System.currentTimeMillis() - start);
            }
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

    /**
     * The IDs of the BlueMap maps rendering each world the images are in.
     * <p>
     * The worlds themselves are resolved on the main thread: the server's
     * world list is not safe to read from the export thread, and a world
     * loading or unloading during the read answers with nothing, which would
     * quietly drop every image in it from the map.
     */
    private static Map<String, List<String>> maps(BlueMapAPI api, List<CustomImage> images)
            throws InterruptedException, ExecutionException {

        Set<String> names = new LinkedHashSet<>();
        for (CustomImage image : images) {

            String name = worldName(image);
            if (name != null) {
                names.add(name);
            }
        }

        Map<String, World> worlds = Bukkit.getScheduler().callSyncMethod(Images.getInstance(), () -> {

            Map<String, World> loaded = new LinkedHashMap<>();
            for (String name : names) {

                World world = Bukkit.getWorld(name);
                if (world != null) {
                    loaded.put(name, world);
                }
            }

            return loaded;
        }).get();

        Map<String, List<String>> maps = new HashMap<>();
        for (Map.Entry<String, World> entry : worlds.entrySet()) {

            List<String> ids = new ArrayList<>(2);
            Optional<BlueMapWorld> blueMapWorld = api.getWorld(entry.getValue());
            if (blueMapWorld.isPresent()) {

                for (BlueMapMap map : blueMapWorld.get().getMaps()) {
                    ids.add(map.getId());
                }
            }

            maps.put(entry.getKey(), ids);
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

    private static int clamp(ConfigurationSection config, String key, int def, int min, int max) {
        return Math.max(min, Math.min(max, config != null ? config.getInt(key, def) : def));
    }
}
