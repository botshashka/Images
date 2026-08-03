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

import com.andavin.images.image.CustomImage;
import com.andavin.util.Logger;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.List;

/**
 * Writes the assets that the web app script reads: the images of every world
 * are grouped into square cells of the world, the images within a cell are
 * packed into as few texture atlases as they fit into and each cell gets a
 * small document describing where its images sit in the world.
 * <p>
 * The cells are what keeps this cheap in the browser no matter how many
 * images there are: only the cells that are near the camera are ever
 * downloaded, uploaded to the GPU or drawn.
 * <p>
 * The documents use single letter keys to keep them small and the script reads
 * them by exactly those names:
 * <ul>
 *     <li>root: {@code v} version, {@code worlds} of map ID to directory</li>
 *     <li>world: {@code cells} of {@code f} file, {@code b} bounds,
 *         {@code n} image count, {@code p} atlas count</li>
 *     <li>cell: {@code pages} of {@code f} file and {@code w}/{@code h} size;
 *         {@code images} of {@code p} page, {@code uv} atlas rectangle,
 *         {@code o} origin, {@code a} across, {@code d} down,
 *         {@code s} size in frames and {@code n} name</li>
 * </ul>
 *
 * @since August 03, 2026
 * @author Andavin
 */
final class BlueMapExporter {

    /**
     * Pixels around each image in an atlas that its edges are smeared into so
     * that neighboring images cannot bleed into each other when filtered.
     */
    private static final int GUTTER = 4;
    private static final String INDEX = "index.json";
    private static final String OLD_SUFFIX = ".old";

    static final class Settings {

        final int resolution, cellSize, pageSize, viewDistance, maxLoadedPages;

        Settings(int resolution, int cellSize, int pageSize, int viewDistance, int maxLoadedPages) {
            this.resolution = resolution;
            this.cellSize = cellSize;
            this.pageSize = pageSize;
            this.viewDistance = viewDistance;
            this.maxLoadedPages = maxLoadedPages;
        }
    }

    private final Path root;
    private final byte[] script;
    private final Settings settings;

    BlueMapExporter(Path root, byte[] script, Settings settings) {
        this.root = root;
        this.script = script;
        this.settings = settings;
    }

    /**
     * Export all of the given images.
     * <p>
     * Everything is written to a staging directory and swapped into place at
     * the end so that the web app never reads a half written set of assets.
     * The staging directory is unique to the export so that two of them can
     * never delete each other's files.
     *
     * @param images The images to export, grouped by the name of the world they are in.
     * @param maps The IDs of the BlueMap maps that each world is rendered by.
     * @param version The version to tag the assets with for cache busting.
     * @return The total number of images that were exported.
     * @throws IOException If the assets could not be written.
     */
    int export(Map<String, List<CustomImage>> images, Map<String, List<String>> maps,
               long version) throws IOException {

        Path staging = this.root.resolveSibling(this.root.getFileName() + ".staging." + version);
        delete(staging);
        Files.createDirectories(staging);

        int total = 0, index = 0;
        JsonObject worlds = new JsonObject();
        for (Map.Entry<String, List<CustomImage>> entry : images.entrySet()) {

            List<String> mapIds = maps.get(entry.getKey());
            if (mapIds == null || mapIds.isEmpty()) {
                continue; // The world is not rendered by BlueMap
            }

            String directory = "w" + index;
            int written = writeWorld(staging.resolve(directory), entry.getValue());
            if (written == 0) {
                delete(staging.resolve(directory));
                continue;
            }

            index++;
            for (String mapId : mapIds) {
                worlds.addProperty(mapId, directory);
            }

            total += written;
        }

        JsonObject document = new JsonObject();
        // A string because the version is a full range long and would lose its
        // low bits to the double that JSON.parse produces for a number
        document.addProperty("v", Long.toString(version));
        document.addProperty("cellSize", this.settings.cellSize);
        document.addProperty("viewDistance", this.settings.viewDistance);
        document.addProperty("maxLoadedPages", this.settings.maxLoadedPages);
        document.add("worlds", worlds);
        write(staging.resolve(INDEX), document);
        write(staging.resolve(BlueMapIntegration.SCRIPT_NAME), this.script);
        swap(staging);
        return total;
    }

    private static List<ImagePlacement> placements(List<CustomImage> images, int resolution) {

        List<ImagePlacement> placements = new ArrayList<>(images.size());
        for (CustomImage image : images) {

            try {

                ImagePlacement placement = ImagePlacement.of(image, resolution);
                if (placement != null) {
                    placements.add(placement);
                }
            } catch (ConcurrentModificationException e) {
                // The image was re-rendered while it was being read; it will be
                // picked up by the next export since that changes the version
                Logger.debug("Skipping image {} that changed while exporting", image.getImageName());
            } catch (RuntimeException e) {
                Logger.warn(e, "Failed to export image {} for BlueMap", image.getImageName());
            }
        }

        return placements;
    }

    private int writeWorld(Path directory, List<CustomImage> images) throws IOException {

        // The images are sorted into cells before any of them are rendered so
        // that only one cell worth of textures is ever held in memory; a server
        // with thousands of images holds hundreds of megabytes of map pixels
        // and rendering them all at once on top of that is not affordable
        Map<Long, List<CustomImage>> cells = new LinkedHashMap<>();
        for (CustomImage image : images) {

            Long key = cell(image);
            if (key != null) {
                cells.computeIfAbsent(key, k -> new ArrayList<>()).add(image);
            }
        }

        int total = 0;
        Files.createDirectories(directory);
        JsonArray entries = new JsonArray();
        for (Map.Entry<Long, List<CustomImage>> entry : cells.entrySet()) {

            List<ImagePlacement> placements = placements(entry.getValue(), this.settings.resolution);
            if (placements.isEmpty()) {
                continue;
            }

            String name = "c" + (int) (entry.getKey() >> 32) + "_" + entry.getKey().intValue();
            JsonObject cell = new JsonObject();
            cell.addProperty("f", name);
            cell.add("b", bounds(placements));
            cell.addProperty("n", placements.size());
            // The atlas count so that the script can keep to its texture budget
            // without having to load a cell to discover how big it is
            cell.addProperty("p", writeCell(directory, name, placements));
            entries.add(cell);
            total += placements.size();
        }

        JsonObject document = new JsonObject();
        document.add("cells", entries);
        write(directory.resolve(INDEX), document);
        return total;
    }

    /**
     * Write a cell and return how many atlas pages it was packed into.
     */
    private int writeCell(Path directory, String name,
                          List<ImagePlacement> placements) throws IOException {

        List<Tile> tiles = layout(placements);
        JsonArray pages = new JsonArray(), images = new JsonArray();
        int count = tiles.get(tiles.size() - 1).page + 1;
        for (int page = 0; page < count; page++) {

            int width = 0, height = 0;
            List<Tile> onPage = new ArrayList<>();
            for (Tile tile : tiles) {

                if (tile.page == page) {
                    onPage.add(tile);
                    width = Math.max(width, tile.x + tile.texture.getWidth() + GUTTER);
                    height = Math.max(height, tile.y + tile.texture.getHeight() + GUTTER);
                }
            }

            // Allocated at exactly the size it is filled to rather than at the
            // full page size, which most cells come nowhere close to using
            BufferedImage atlas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = atlas.createGraphics();
            for (Tile tile : onPage) {
                draw(graphics, tile);
                images.add(image(tile, page));
            }

            graphics.dispose();
            String file = name + "_" + page + ".png";
            try (OutputStream out = Files.newOutputStream(directory.resolve(file))) {
                ImageIO.write(atlas, "png", out);
            }

            JsonObject entry = new JsonObject();
            entry.addProperty("f", file);
            entry.addProperty("w", width);
            entry.addProperty("h", height);
            pages.add(entry);
        }

        JsonObject document = new JsonObject();
        document.add("pages", pages);
        document.add("images", images);
        write(directory.resolve(name + ".json"), document);
        return count;
    }

    private static JsonObject image(Tile tile, int page) {

        ImagePlacement placement = tile.placement;
        JsonObject entry = new JsonObject();
        entry.addProperty("p", page);
        entry.add("uv", array(tile.x, tile.y,
                tile.texture.getWidth(), tile.texture.getHeight()));
        entry.add("o", array(placement.origin));
        entry.add("a", array(placement.across));
        entry.add("d", array(placement.down));
        entry.add("s", array(placement.width, placement.height));
        entry.addProperty("n", placement.name);
        return entry;
    }

    /**
     * Work out where every image of a cell sits within its atlas using a
     * simple shelf packing, without drawing any of them.
     */
    private List<Tile> layout(List<ImagePlacement> placements) {

        List<ImagePlacement> sorted = new ArrayList<>(placements);
        sorted.sort(Comparator.comparingInt((ImagePlacement placement) ->
                placement.texture.getHeight()).reversed());

        // Measured against the space a tile can actually occupy so that a
        // rescaled texture and its gutter together always fit within a page
        int usable = this.settings.pageSize - GUTTER * 2;
        List<Tile> tiles = new ArrayList<>(placements.size());
        int page = 0, x = 0, y = 0, shelf = 0;
        for (ImagePlacement placement : sorted) {

            BufferedImage texture = placement.texture;
            if (texture.getWidth() > usable || texture.getHeight() > usable) {

                double scale = Math.min((double) usable / texture.getWidth(),
                        (double) usable / texture.getHeight());
                texture = ImagePlacement.scale(texture,
                        Math.max((int) (texture.getWidth() * scale), 1),
                        Math.max((int) (texture.getHeight() * scale), 1));
            }

            int width = texture.getWidth() + GUTTER * 2;
            int height = texture.getHeight() + GUTTER * 2;
            if (x + width > this.settings.pageSize) {
                x = 0;
                y += shelf;
                shelf = 0;
            }

            if (y + height > this.settings.pageSize) {
                page++;
                x = 0;
                y = 0;
                shelf = 0;
            }

            tiles.add(new Tile(placement, texture, page, x + GUTTER, y + GUTTER));
            x += width;
            shelf = Math.max(shelf, height);
        }

        return tiles;
    }

    /**
     * Draw a tile along with a border smeared out of its edge pixels so that
     * filtering the atlas never samples the empty space around it.
     */
    private static void draw(Graphics2D graphics, Tile tile) {

        BufferedImage texture = tile.texture;
        int x = tile.x, y = tile.y;
        int width = texture.getWidth(), height = texture.getHeight();
        graphics.drawImage(texture, x, y, null);
        graphics.drawImage(texture, x - GUTTER, y, x, y + height,
                0, 0, 1, height, null);
        graphics.drawImage(texture, x + width, y, x + width + GUTTER, y + height,
                width - 1, 0, width, height, null);
        graphics.drawImage(texture, x, y - GUTTER, x + width, y,
                0, 0, width, 1, null);
        graphics.drawImage(texture, x, y + height, x + width, y + height + GUTTER,
                0, height - 1, width, height, null);
        // The corners are covered by none of the edges and would otherwise
        // erode the corner pixel of every image at a distance
        graphics.drawImage(texture, x - GUTTER, y - GUTTER, x, y,
                0, 0, 1, 1, null);
        graphics.drawImage(texture, x + width, y - GUTTER, x + width + GUTTER, y,
                width - 1, 0, width, 1, null);
        graphics.drawImage(texture, x - GUTTER, y + height, x, y + height + GUTTER,
                0, height - 1, 1, height, null);
        graphics.drawImage(texture, x + width, y + height,
                x + width + GUTTER, y + height + GUTTER,
                width - 1, height - 1, width, height, null);
    }

    /**
     * The cell an image belongs to, worked out from its position alone so
     * that its pixels do not have to be rendered to place it.
     *
     * @return The key of the cell or {@code null} if it could not be found.
     */
    private Long cell(CustomImage image) {

        try {

            Location anchor = image.getLocation();
            BlockFace[] axes = image.axes();
            double[] origin = ImagePlacement.origin(image.getDirection(), axes[0], axes[1], anchor);
            long x = Math.floorDiv((int) Math.floor(origin[0]), this.settings.cellSize);
            long z = Math.floorDiv((int) Math.floor(origin[2]), this.settings.cellSize);
            return x << 32 | z & 0xFFFFFFFFL;
        } catch (RuntimeException e) {
            // Most likely the world the image is in has been unloaded
            Logger.warn(e, "Failed to place image {} on the BlueMap web map", image.getImageName());
            return null;
        }
    }

    private static JsonArray bounds(List<ImagePlacement> placements) {

        double[] bounds = {
                Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE,
                -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE
        };

        for (ImagePlacement placement : placements) {

            for (int corner = 0; corner < 4; corner++) {

                double across = (corner & 1) == 0 ? 0 : placement.width;
                double down = (corner & 2) == 0 ? 0 : placement.height;
                for (int axis = 0; axis < 3; axis++) {

                    double value = placement.origin[axis] +
                            placement.across[axis] * across + placement.down[axis] * down;
                    bounds[axis] = Math.min(bounds[axis], value);
                    bounds[axis + 3] = Math.max(bounds[axis + 3], value);
                }
            }
        }

        return array(bounds);
    }

    private static JsonArray array(int... values) {

        JsonArray array = new JsonArray();
        for (int value : values) {
            array.add(new JsonPrimitive(value));
        }

        return array;
    }

    private static JsonArray array(double... values) {

        JsonArray array = new JsonArray();
        for (double value : values) {
            // Trimmed to millimeter precision; these are block positions and
            // the extra digits only bloat the document
            array.add(new JsonPrimitive(Math.round(value * 1000.0) / 1000.0));
        }

        return array;
    }

    private static void write(Path file, JsonObject document) throws IOException {
        write(file, document.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void write(Path file, byte[] content) throws IOException {
        Files.write(file, content);
    }

    private void swap(Path staging) throws IOException {

        Path old = this.root.resolveSibling(this.root.getFileName() + OLD_SUFFIX);
        delete(old);
        if (Files.exists(this.root)) {
            Files.move(this.root, old);
        }

        try {
            Files.move(staging, this.root);
        } catch (IOException e) {

            if (Files.exists(old)) { // Put the previous assets back

                try {
                    Files.move(old, this.root);
                } catch (IOException rollback) {
                    e.addSuppressed(rollback);
                }
            }

            throw e;
        }

        try {
            delete(old);
        } catch (IOException e) {
            // The new assets are already in place, so failing to clear the
            // previous ones must not fail the export and have it all done again
            Logger.warn(e, "Failed to delete the previous BlueMap assets");
        }
    }

    private static void delete(Path path) throws IOException {

        if (!Files.exists(path)) {
            return;
        }

        Files.walkFileTree(path, new SimpleFileVisitor<Path>() {

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException e) throws IOException {

                if (e != null) {
                    throw e;
                }

                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * The place an image was given within an atlas page.
     */
    private static final class Tile {

        private final ImagePlacement placement;
        private final BufferedImage texture;
        private final int page, x, y;

        Tile(ImagePlacement placement, BufferedImage texture, int page, int x, int y) {
            this.placement = placement;
            this.texture = texture;
            this.page = page;
            this.x = x;
            this.y = y;
        }
    }
}
