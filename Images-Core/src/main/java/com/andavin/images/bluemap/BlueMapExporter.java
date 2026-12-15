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
 * downloaded, uploaded to the GPU or drawn. They are also what keeps it cheap
 * on the server: a cell's file name carries the hash of the images in it, so
 * an export rewrites only the cells whose contents actually moved and leaves
 * every other cell's atlas where it already is. One repainted sign does not
 * re-encode every PNG on the server or bust every browser's cache.
 * <p>
 * Nothing being served is moved or deleted while anything still refers to it.
 * New cells are written under names nothing points at yet, the indexes that
 * name them are replaced atomically from the leaves up, and only then are the
 * files nothing points at any more swept away. A request landing at any moment
 * of that gets one whole, consistent set of assets.
 * <p>
 * A cell is written once it has stopped changing: its hash has to come back
 * the same on two consecutive passes. A bulk command adding a few hundred
 * images therefore results in one export rather than one per image — and,
 * because the rule is per cell, a sign repainting every few seconds delays
 * only its own cell instead of holding up the whole map.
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
    private static final String TEMP_SUFFIX = ".writing";
    /**
     * Stands in for the hash of an image that cannot be read right now, which
     * in practice means its world has been unloaded. A fixed value keeps the
     * cell holding it stable rather than rewriting it on every pass.
     */
    private static final long UNAVAILABLE = 0x5D_EA_DB_EE_FL;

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

    /**
     * What is on disk for one cell, and what was last seen of the images in it.
     */
    private static final class Cell {

        private long seen = Long.MIN_VALUE;
        private long written = Long.MIN_VALUE;
        /** What the world index says about this cell, or null until it is written. */
        private JsonObject entry;
        private String file;
        private int pages;
    }

    private static final class WorldAssets {

        private final String directory;
        private final Map<Long, Cell> cells = new LinkedHashMap<>();

        WorldAssets(String directory) {
            this.directory = directory;
        }
    }

    private final Path root;
    private final Settings settings;
    private final Map<String, WorldAssets> worlds = new LinkedHashMap<>();
    private long version;

    BlueMapExporter(Path root, Settings settings) {
        this.root = root;
        this.settings = settings;
    }

    /**
     * Forget everything believed to be on disk.
     * <p>
     * Called when BlueMap reloads, which throws away the whole web root: what
     * was written before it is gone, so every cell has to be written again
     * even though none of the images changed.
     */
    void reset() {
        this.worlds.clear();
    }

    /**
     * Export the cells whose images have changed and settled since the last
     * pass, leaving every other cell's assets exactly as they are.
     *
     * @param images The images to export, grouped by the name of the world they are in.
     * @param maps The IDs of the BlueMap maps that each world is rendered by.
     * @return The number of images written this pass; zero when nothing moved.
     * @throws IOException If the assets could not be written.
     */
    int export(Map<String, List<CustomImage>> images,
               Map<String, List<String>> maps) throws IOException {

        int written = 0;
        boolean changed = false;
        JsonObject worldsDocument = new JsonObject();
        Set<String> live = new HashSet<>();
        for (Map.Entry<String, List<CustomImage>> entry : images.entrySet()) {

            List<String> mapIds = maps.get(entry.getKey());
            if (mapIds == null || mapIds.isEmpty()) {
                continue; // The world is not rendered by BlueMap
            }

            WorldAssets world = this.worlds.computeIfAbsent(entry.getKey(),
                    name -> new WorldAssets(directoryFor(name)));
            Written result = writeWorld(world, entry.getValue());
            written += result.images;
            changed |= result.changed;
            if (result.empty) {
                continue; // Nothing of this world is on disk to point at
            }

            live.add(world.directory);
            for (String mapId : mapIds) {
                worldsDocument.addProperty(mapId, world.directory);
            }
        }

        // A world whose images are all gone keeps neither its state nor its files
        changed |= this.worlds.keySet().removeIf(name -> !images.containsKey(name));
        if (!changed) {
            return 0;
        }

        this.version++;
        JsonObject document = new JsonObject();
        // A string because the version is a full range long and would lose its
        // low bits to the double that JSON.parse produces for a number
        document.addProperty("v", Long.toString(this.version));
        document.addProperty("cellSize", this.settings.cellSize);
        document.addProperty("viewDistance", this.settings.viewDistance);
        document.addProperty("maxLoadedPages", this.settings.maxLoadedPages);
        document.add("worlds", worldsDocument);
        // Last, and atomically: until this lands every reader is served the
        // previous index, whose files are all still where it says they are
        write(this.root.resolve(INDEX), document);
        sweepWorlds(live);
        return written;
    }

    /**
     * What one world's pass did.
     */
    private static final class Written {

        private final int images;
        private final boolean changed, empty;

        Written(int images, boolean changed, boolean empty) {
            this.images = images;
            this.changed = changed;
            this.empty = empty;
        }
    }

    /**
     * Write the cells of one world that need it and replace its index.
     */
    private Written writeWorld(WorldAssets world, List<CustomImage> images) throws IOException {

        Map<Long, List<CustomImage>> byCell = new LinkedHashMap<>();
        for (CustomImage image : images) {

            Long key = cell(image);
            if (key != null) {
                byCell.computeIfAbsent(key, k -> new ArrayList<>()).add(image);
            }
        }

        Path directory = this.root.resolve(world.directory);
        boolean changed = world.cells.keySet().removeIf(key -> !byCell.containsKey(key));
        int written = 0;
        for (Map.Entry<Long, List<CustomImage>> entry : byCell.entrySet()) {

            Cell cell = world.cells.computeIfAbsent(entry.getKey(), key -> new Cell());
            long hash = hash(entry.getValue());
            boolean settled = cell.seen == hash;
            cell.seen = hash;
            if (cell.written == hash || !settled) {
                // Already current, or still moving: whatever is on disk stands,
                // and a cell that has never been written simply waits a pass
                continue;
            }

            List<ImagePlacement> placements = placements(entry.getValue(), this.settings.resolution);
            cell.written = hash;
            if (placements.isEmpty()) {
                changed |= cell.entry != null;
                cell.entry = null;
                cell.file = null;
                continue;
            }

            Files.createDirectories(directory);
            String name = "c" + (int) (entry.getKey() >> 32) + "_" + entry.getKey().intValue()
                    + ".v" + Long.toHexString(hash);
            JsonObject document = new JsonObject();
            document.addProperty("f", name);
            document.add("b", bounds(placements));
            document.addProperty("n", placements.size());
            // The atlas count so that the script can keep to its texture budget
            // without having to load a cell to discover how big it is
            int pages = writeCell(directory, name, placements);
            document.addProperty("p", pages);
            cell.entry = document;
            cell.file = name;
            cell.pages = pages;
            written += placements.size();
            changed = true;
        }

        JsonArray entries = new JsonArray();
        for (Cell cell : world.cells.values()) {

            if (cell.entry != null) {
                entries.add(cell.entry);
            }
        }

        if (!changed) {
            return new Written(written, false, entries.size() == 0);
        }

        if (entries.size() == 0) {
            delete(directory);
            return new Written(written, true, true);
        }

        Files.createDirectories(directory);
        JsonObject document = new JsonObject();
        document.add("cells", entries);
        // Before the root index names it, so a reader following the new root
        // never arrives at a world index that is still the previous one
        write(directory.resolve(INDEX), document);
        sweepCells(directory, world);
        return new Written(written, true, false);
    }

    /**
     * Delete everything in a world directory that its index no longer names.
     * <p>
     * Only ever after the index that superseded them is in place, so a reader
     * already holding the previous index still finds the files it names.
     */
    private void sweepCells(Path directory, WorldAssets world) {

        Set<String> keep = new HashSet<>();
        keep.add(INDEX);
        for (Cell cell : world.cells.values()) {

            if (cell.file == null) {
                continue;
            }

            keep.add(cell.file + ".json");
            for (int page = 0; page < cell.pages; page++) {
                keep.add(cell.file + "_" + page + ".png");
            }
        }

        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {

            for (Path file : files) {

                if (!keep.contains(file.getFileName().toString())) {
                    Files.deleteIfExists(file);
                }
            }
        } catch (IOException e) {
            // The new assets are in place and correct; a file left behind
            // costs disk rather than correctness, and the next pass retries
            Logger.warn(e, "Failed to clear superseded BlueMap assets in {}", directory);
        }
    }

    /**
     * Delete the directories of worlds that are no longer exported.
     */
    private void sweepWorlds(Set<String> live) {

        try (DirectoryStream<Path> entries = Files.newDirectoryStream(this.root)) {

            for (Path entry : entries) {

                String name = entry.getFileName().toString();
                if (name.startsWith("w") && !live.contains(name) && Files.isDirectory(entry)) {
                    delete(entry);
                }
            }
        } catch (IOException e) {
            Logger.warn(e, "Failed to clear the assets of worlds no longer on the web map");
        }
    }

    /**
     * A directory name derived from the world's own name, so that a world
     * keeps its assets across restarts and across other worlds coming and
     * going. A positional name would shift every remaining world's directory
     * the moment one of them lost its last image.
     */
    private static String directoryFor(String world) {
        return "w" + Integer.toHexString(world.hashCode());
    }

    /**
     * A value that changes whenever anything exported about any image of a
     * cell changes: where it is, how big it is, what it is called or how many
     * times it has been rendered.
     */
    private static long hash(List<CustomImage> images) {

        long hash = images.size();
        for (CustomImage image : images) {
            // Summed so that the order the images are stored in does not
            // matter, but mixed first so that a change to one field cannot
            // cancel out an equal and opposite change to another
            hash += mix(hash(image));
        }

        return hash;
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
                // picked up by the next export since that changes the hash
                Logger.debug("Skipping image {} that changed while exporting", image.getImageName());
            } catch (RuntimeException e) {
                Logger.warn(e, "Failed to export image {} for BlueMap", image.getImageName());
            }
        }

        return placements;
    }

    /**
     * Write a cell and return how many atlas pages it was packed into.
     */
    private int writeCell(Path directory, String name,
                          List<ImagePlacement> placements) throws IOException {

        List<List<Tile>> pageTiles = layout(placements);
        JsonArray pages = new JsonArray(), images = new JsonArray();
        for (int page = 0; page < pageTiles.size(); page++) {

            List<Tile> onPage = pageTiles.get(page);
            int width = 0, height = 0;
            for (Tile tile : onPage) {
                width = Math.max(width, tile.x + tile.texture.getWidth() + GUTTER);
                height = Math.max(height, tile.y + tile.texture.getHeight() + GUTTER);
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

                // Answers false rather than throwing when nothing is registered
                // to write the format, which would leave an empty file that the
                // browser rejects and drops the whole cell over
                if (!ImageIO.write(atlas, "png", out)) {
                    throw new IOException("no PNG writer is registered to write " + file);
                }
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
        return pageTiles.size();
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
     *
     * @return The tiles of each page, in page order.
     */
    private List<List<Tile>> layout(List<ImagePlacement> placements) {

        List<ImagePlacement> sorted = new ArrayList<>(placements);
        sorted.sort(Comparator.comparingInt((ImagePlacement placement) ->
                placement.texture.getHeight()).reversed());

        // Measured against the space a tile can actually occupy so that a
        // rescaled texture and its gutter together always fit within a page
        int usable = this.settings.pageSize - GUTTER * 2;
        List<List<Tile>> pages = new ArrayList<>();
        pages.add(new ArrayList<>());
        int x = 0, y = 0, shelf = 0;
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
                pages.add(new ArrayList<>());
                x = 0;
                y = 0;
                shelf = 0;
            }

            pages.get(pages.size() - 1).add(new Tile(placement, texture, x + GUTTER, y + GUTTER));
            x += width;
            shelf = Math.max(shelf, height);
        }

        return pages;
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

    /**
     * Replace a document in a single step, so that a reader gets either all of
     * the previous one or all of this one and never a half written file.
     */
    private static void write(Path file, JsonObject document) throws IOException {

        byte[] content = document.toString().getBytes(StandardCharsets.UTF_8);
        Path temporary = file.resolveSibling(file.getFileName() + TEMP_SUFFIX);
        Files.write(temporary, content);
        try {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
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
        private final int x, y;

        Tile(ImagePlacement placement, BufferedImage texture, int x, int y) {
            this.placement = placement;
            this.texture = texture;
            this.x = x;
            this.y = y;
        }
    }
}
