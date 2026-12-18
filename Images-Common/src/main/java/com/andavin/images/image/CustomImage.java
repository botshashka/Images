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
package com.andavin.images.image;

import com.andavin.images.MapHelper;
import com.andavin.util.LocationUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.*;
import java.util.List;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkState;
import static java.util.Collections.emptySet;

/**
 * @since September 20, 2019
 * @author Andavin
 */
public class CustomImage implements Serializable {

    private static final long serialVersionUID = 152608317193555652L;

    public static final UUID UNKNOWN_CREATOR = new UUID(
            -7650016060676093479L, -6847602434101430799L);
    /**
     * The width and height, in pixels, of the map held by a single
     * item frame of an image.
     */
    public static final int PIXELS_PER_FRAME = 128;

    private transient int id = -1;
    private transient int renders;
    private transient Location location;
    /**
     * Whether this image is owned by another plugin and lives only as
     * long as that plugin keeps it registered. A live image is never
     * written to the database: its pixels are a pure function of that
     * plugin's data, which re-registers it on every startup.
     */
    private transient boolean live;
    /**
     * How many ticks each frame of an animated live image shows for, or 0
     * for an image that shows one picture. Never stored: only a live image
     * animates, and its owner paints it again on every startup.
     */
    private transient int ticksPerFrame;
    private transient int frameCount;

    private final UUID creator;
    private String imageName;
    private final BlockFace direction;
    private final Map<Integer, CustomImageSection> sections = new HashMap<>();
    /**
     * The placed size of this image in frames. Persisted so that re-rendering
     * from a source file keeps the footprint the image was originally placed
     * at rather than falling back to the file's natural size. Zero for images
     * that were serialized before this field existed; {@link #placedSize()}
     * recovers the size from the sections in that case.
     */
    private int xSections, ySections;

    public CustomImage(String imageName, Location location, BlockFace direction, BufferedImage image) {
        this(UNKNOWN_CREATOR, imageName, location, direction, image);
    }

    public CustomImage(UUID creator, String imageName, Location location,
                       BlockFace direction, BufferedImage image) {
        this.imageName = imageName;
        this.direction = direction;
        this.location = location;
        this.creator = creator;
        this.update(image, 0, 0);
    }

    /**
     * An image whose pixels arrive already in map colors, so that nothing
     * is quantised here: an owner that renders off the main thread can
     * convert there too, and leave the main thread only the sections to
     * lay out and the packets to send.
     *
     * @param imageName The name of the image.
     * @param location The top left block of the image.
     * @param direction The direction the image faces, out of the wall.
     * @param width The width of the image in frames.
     * @param height The height of the image in frames.
     * @param pixels The map color of every pixel, row by row, {@code width}
     *               frames of 128 pixels across and {@code height} down.
     */
    public CustomImage(String imageName, Location location, BlockFace direction,
                       int width, int height, byte[] pixels) {
        this.imageName = imageName;
        this.direction = direction;
        this.location = location;
        this.creator = UNKNOWN_CREATOR;
        checkPixels(pixels, width, height);
        this.layOut(width, height, (x, y, loc, rotation) -> new CustomImageSection(
                loc, direction, rotation, cell(pixels, width, x, y)));
    }

    /**
     * Get the ID of this image that is used for
     * a database.
     *
     * @return The database ID.
     */
    public int getId() {
        return id;
    }

    /**
     * Set the ID of this image that is used for
     * the database.
     *
     * @param id The ID to set to.
     */
    public void setId(int id) {
        this.id = id;
    }

    /**
     * Get the unique ID of the player who created
     * this image.
     *
     * @return The image creator or {@link #UNKNOWN_CREATOR} if
     *         there is no creator.
     */
    public UUID getCreator() {
        return creator;
    }

    /**
     * Get the name of the image file.
     *
     * @return The image name.
     */
    public String getImageName() {
        return imageName;
    }

    public void setImageName(String imageName) {
        this.imageName = imageName;
    }

    public boolean isLive() {
        return live;
    }

    public void setLive(boolean live) {
        this.live = live;
    }

    /**
     * Repaint this image from the given {@link BufferedImage} without
     * touching its item frames.
     * <p>
     * Where {@link #rerender(BufferedImage)} destroys every section and
     * spawns new frames with new map IDs, this keeps all of them and sends
     * one map data packet per section whose pixels actually changed, to the
     * players those sections are currently shown to. A one-band change to a
     * tall image costs one packet; an identical image costs nothing at all.
     * <p>
     * The render count is bumped whenever anything changed, so consumers
     * mirroring the pixels (the BlueMap export) see the repaint too.
     *
     * @param image The image to repaint from; scaled to the placed footprint.
     * @return Whether any section changed.
     */
    public boolean repaint(BufferedImage image) {
        return this.repaint(Collections.singletonList(image), 0);
    }

    /**
     * Repaint this image as an animation: one picture per frame, each shown
     * for the same number of ticks, in place and without touching its item
     * frames.
     * <p>
     * Every section keeps one map per distinct picture it shows and sends
     * them all when it is shown, so stepping through the frames afterwards
     * sends no pixels at all: {@link #showFrame} only tells each frame to
     * hold another map. Sections whose part of the picture is the same in
     * every frame stay on one map and never change. A single frame is a
     * still image, exactly as {@link #repaint(BufferedImage)} paints it.
     * <p>
     * Which frame shows is not decided here, so that every animation can
     * step on one shared clock; call {@link #showFrame} after this.
     *
     * @param frames The pictures to show in turn, all scaled to the placed
     *               footprint; at least one.
     * @param ticksPerFrame How long each frame shows; at least 1 when there
     *                      is more than one frame, ignored otherwise.
     * @return Whether any section changed.
     */
    public boolean repaint(List<BufferedImage> frames, int ticksPerFrame) {

        checkArgument(!frames.isEmpty(), "an image has at least one frame");
        checkArgument(frames.size() == 1 || ticksPerFrame > 0,
                "an animation shows each frame for at least one tick, not %s", ticksPerFrame);
        boolean changed = false;
        int[] size = this.placedSize();
        if (size[0] == 0 || this.sections.isEmpty()) {
            // Nothing is placed to repaint; lay out the first frame, then
            // paint the rest over it as an ordinary repaint would.
            this.rerender(frames.get(0));
            size = this.placedSize();
            changed = true;
        }

        List<BufferedImage> scaled = new ArrayList<>(frames.size());
        for (BufferedImage frame : frames) {
            scaled.add(resize(frame, size[0], size[1]));
        }

        BlockFace[] axes = this.axes();
        int count = scaled.size();
        for (CustomImageSection section : this.sections.values()) {

            int[] cell = this.cellOf(section, axes, size);
            if (cell == null) {
                continue;
            }

            int x = cell[0], y = cell[1];

            // Quantising is the expensive half of a repaint - a palette match per pixel, 16K
            // of them per section and frame - and a repaint typically changes one band of a
            // sign and leaves the rest identical. Comparing the source first skips those
            // outright; a frame whose source some frame was already painted from reuses its
            // pixels; and frames whose source is identical are quantised once.
            int[][] sources = new int[count][];
            int[] hashes = new int[count];
            for (int frame = 0; frame < count; frame++) {
                sources[frame] = scaled.get(frame).getRGB(x * PIXELS_PER_FRAME, y * PIXELS_PER_FRAME,
                        PIXELS_PER_FRAME, PIXELS_PER_FRAME, null, 0, PIXELS_PER_FRAME);
                hashes[frame] = Arrays.hashCode(sources[frame]);
            }

            if (section.holdsSource(hashes)) {
                continue;
            }

            List<byte[]> pixels = new ArrayList<>(count);
            for (int frame = 0; frame < count; frame++) {
                byte[] held = section.paintedFrom(hashes[frame]);
                pixels.add(held != null ? held : quantised(scaled, sources, pixels, frame, x, y));
            }

            changed |= section.repaint(pixels);
            section.sourcePainted(hashes);
        }

        this.frameCount = count;
        this.ticksPerFrame = count > 1 ? ticksPerFrame : 0;
        if (changed) {
            this.renders++;
        }

        return changed;
    }

    /**
     * One frame of one section in map colors: the pixels of an earlier frame
     * with the same source where there is one, so that the parts of an
     * animation that do not change are quantised once.
     */
    private static byte[] quantised(List<BufferedImage> frames, int[][] sources,
                                    List<byte[]> done, int frame, int x, int y) {

        for (int earlier = 0; earlier < frame; earlier++) {

            if (Arrays.equals(sources[earlier], sources[frame])) {
                return done.get(earlier);
            }
        }

        return MapHelper.getPixels(frames.get(frame).getSubimage(
                x * PIXELS_PER_FRAME, y * PIXELS_PER_FRAME, PIXELS_PER_FRAME, PIXELS_PER_FRAME));
    }

    /**
     * Repaint this image from pixels already in map colors, one array per
     * frame of the animation, in place and without touching its item frames.
     * <p>
     * The same repaint as {@link #repaint(List, int)} with the quantising
     * left to the caller, which is the expensive half: what remains is
     * cutting each frame into its sections and comparing them with what
     * every section already holds, so only maps whose pixels changed are
     * sent. Nothing is scaled, so every frame must be at the placed size.
     * <p>
     * As with the other repaint, call {@link #showFrame} after this.
     *
     * @param frames The map color of every pixel of each frame, row by row,
     *               at the placed size; at least one.
     * @param ticksPerFrame How long each frame shows; at least 1 when there
     *                      is more than one frame, ignored otherwise.
     * @return Whether any section changed.
     */
    public boolean repaintQuantised(List<byte[]> frames, int ticksPerFrame) {

        checkArgument(!frames.isEmpty(), "an image has at least one frame");
        checkArgument(frames.size() == 1 || ticksPerFrame > 0,
                "an animation shows each frame for at least one tick, not %s", ticksPerFrame);
        int[] size = this.placedSize();
        checkState(size[0] > 0 && !this.sections.isEmpty(), "nothing is placed to repaint");
        for (byte[] frame : frames) {
            checkPixels(frame, size[0], size[1]);
        }

        boolean changed = false;
        BlockFace[] axes = this.axes();
        for (CustomImageSection section : this.sections.values()) {

            int[] cell = this.cellOf(section, axes, size);
            if (cell == null) {
                continue;
            }

            List<byte[]> pixels = new ArrayList<>(frames.size());
            for (byte[] frame : frames) {
                pixels.add(cell(frame, size[0], cell[0], cell[1]));
            }

            changed |= section.repaint(pixels);
            // What the section was last quantised from no longer describes
            // what it holds, so a later repaint from pictures must not
            // trust it to skip anything.
            section.forgetSource();
        }

        this.frameCount = frames.size();
        this.ticksPerFrame = frames.size() > 1 ? ticksPerFrame : 0;
        if (changed) {
            this.renders++;
        }

        return changed;
    }

    /**
     * Which cell of the grid a section is, as {@code {x, y}}: its offset
     * from the anchor along each axis, which is how {@link #layOut} placed
     * it. Null for a section outside the placed size.
     */
    private int[] cellOf(CustomImageSection section, BlockFace[] axes, int[] size) {

        Location loc = section.getLocation();
        int dx = loc.getBlockX() - this.location.getBlockX();
        int dy = loc.getBlockY() - this.location.getBlockY();
        int dz = loc.getBlockZ() - this.location.getBlockZ();
        int x = dx * axes[0].getModX() + dy * axes[0].getModY() + dz * axes[0].getModZ();
        int y = dx * axes[1].getModX() + dy * axes[1].getModY() + dz * axes[1].getModZ();
        if (x < 0 || size[0] <= x || y < 0 || size[1] <= y) {
            return null;
        }

        return new int[] { x, y };
    }

    /**
     * Fails unless these are the map colors of an image this many frames
     * wide and tall: one byte per pixel, 128 pixels to a frame each way.
     */
    private static void checkPixels(byte[] pixels, int width, int height) {
        checkArgument(width > 0 && height > 0, "an image is at least one frame each way, not %sx%s",
                width, height);
        checkArgument(pixels.length == width * height * PIXELS_PER_FRAME * PIXELS_PER_FRAME,
                "%s bytes are not the pixels of a %sx%s image", pixels.length, width, height);
    }

    /**
     * One section's 128x128 pixels, cut out of the map colors of a whole
     * image this many frames wide.
     */
    private static byte[] cell(byte[] pixels, int width, int x, int y) {

        int stride = width * PIXELS_PER_FRAME;
        int origin = y * PIXELS_PER_FRAME * stride + x * PIXELS_PER_FRAME;
        byte[] cell = new byte[PIXELS_PER_FRAME * PIXELS_PER_FRAME];
        for (int row = 0; row < PIXELS_PER_FRAME; row++) {
            System.arraycopy(pixels, origin + row * stride, cell, row * PIXELS_PER_FRAME,
                    PIXELS_PER_FRAME);
        }

        return cell;
    }

    /**
     * Whether this image steps through more than one picture.
     *
     * @return Whether the image is animated.
     */
    public boolean isAnimated() {
        return this.ticksPerFrame > 0;
    }

    /**
     * Show whichever frame of the animation falls on the given tick of a
     * clock shared by every animation, so that animations of the same
     * timing step together however long ago each was painted.
     * <p>
     * Costs nothing for a section already showing that frame's map. Call
     * it for a still image too after a repaint: it puts back the only
     * picture an image that stopped animating has left.
     *
     * @param tick The shared clock's tick.
     */
    public void showFrame(long tick) {

        int frame = this.ticksPerFrame > 0
                ? (int) (tick / this.ticksPerFrame % this.frameCount) : 0;
        for (CustomImageSection section : this.sections.values()) {
            section.showFrame(frame);
        }
    }

    /**
     * Re-render this image from the given {@link BufferedImage} at the same
     * location, direction and placed size. The source is scaled to the
     * footprint this image already occupies, so re-reading a file never
     * resizes an image that was placed at a scale.
     *
     * @param image The image to re-render from.
     */
    public void rerender(BufferedImage image) {
        this.rerender(image, false);
    }

    /**
     * Re-render this image from the given {@link BufferedImage} at the same
     * location and direction.
     *
     * @param image The image to re-render from.
     * @param resize Whether to adopt the natural size of the given image
     *               rather than keeping the footprint this image is
     *               currently placed at.
     */
    public void rerender(BufferedImage image, boolean resize) {

        if (resize) {
            this.update(image, 0, 0);
            return;
        }

        int[] size = this.placedSize();
        this.update(image, size[0], size[1]);
    }

    /**
     * Get the width of this image in item frames.
     *
     * @return The width in frames.
     */
    public int getFrameWidth() {
        return this.placedSize()[0];
    }

    /**
     * Get the height of this image in item frames.
     *
     * @return The height in frames.
     */
    public int getFrameHeight() {
        return this.placedSize()[1];
    }

    /**
     * The size of this image in frames as {@code {x, y}} or {@code {0, 0}} if
     * it cannot be determined and the source image's natural size should be
     * used instead.
     * <p>
     * Synchronized because recovering the size of an image placed before it
     * was persisted walks the sections and caches what it finds: the BlueMap
     * export asks for the size off the main thread, and reading a half
     * rebuilt section map would cache a footprint that truncates the image
     * for good.
     */
    private synchronized int[] placedSize() {

        if (this.xSections > 0 && this.ySections > 0) {
            return new int[] { this.xSections, this.ySections };
        }

        // Placed before the size was persisted; recover it from the layout of
        // the sections, which are always a full grid around this location.
        if (this.sections.isEmpty()) {
            return new int[] { 0, 0 };
        }

        BlockFace[] axes = axes(direction, location);
        Set<Integer> across = new HashSet<>(), down = new HashSet<>();
        for (CustomImageSection section : this.sections.values()) {

            Location loc = section.getLocation();
            across.add(coordinateAlong(axes[0], loc));
            down.add(coordinateAlong(axes[1], loc));
        }

        // Keep the recovered footprint so that the sections only ever have to
        // be scanned once rather than on every query for the size
        this.xSections = across.size();
        this.ySections = down.size();
        return new int[] { this.xSections, this.ySections };
    }

    /**
     * The block coordinate of the given location along the single
     * axis that the given direction runs on.
     */
    private static int coordinateAlong(BlockFace axis, Location location) {

        if (axis.getModX() != 0) {
            return location.getBlockX();
        }

        return axis.getModY() != 0 ? location.getBlockY() : location.getBlockZ();
    }

    /**
     * Get the direction in which this image is facing.
     *
     * @return The direction.
     */
    public BlockFace getDirection() {
        return direction;
    }

    /**
     * Get the {@link Location} of the first (top left) section of
     * this image; the anchor that all sections are placed relative to.
     *
     * @return A copy of the location of this image.
     */
    public Location getLocation() {
        return location.clone();
    }

    /**
     * Get all of the {@link CustomImageSection sections} that
     * make up this image.
     *
     * @return An unmodifiable view of the sections.
     */
    public Collection<CustomImageSection> getSections() {
        return Collections.unmodifiableCollection(this.sections.values());
    }

    /**
     * The number of times this image has been rendered since it was loaded.
     * Consumers that mirror the rendered pixels can compare this against a
     * previously seen value to tell whether the pixels may have changed.
     *
     * @return The number of times this image has been rendered.
     */
    public int getRenderCount() {
        return renders;
    }

    /**
     * The world directions that the X and Y axes of this image's pixels
     * are laid out along.
     * <p>
     * The first element is the direction that the pixel X axis (left to right
     * of the image) runs along and the second is the direction that the pixel
     * Y axis (top to bottom) runs along. For images that are placed flat (i.e.
     * facing {@link BlockFace#UP} or {@link BlockFace#DOWN}) this depends on
     * the direction that the creator of the image was facing, which is stored
     * in the yaw of the image location.
     *
     * @return The directions of the pixel X and Y axes.
     */
    public BlockFace[] axes() {
        return axes(this.direction, this.location);
    }

    private static BlockFace[] axes(BlockFace direction, Location location) {

        switch (direction) {
            case NORTH:
            case SOUTH:
            case EAST:
            case WEST:
                return new BlockFace[] { LocationUtil.rotateLeft(direction, 4), BlockFace.DOWN };
            case UP:
            case DOWN:

                // Flat images are laid out relative to the direction the creator
                // was facing when they placed it, which is kept in the yaw
                BlockFace face = LocationUtil.getCardinalDirection(location).getOppositeFace();
                return new BlockFace[] { LocationUtil.rotateLeft(face, 4),
                        direction == BlockFace.UP ? face : face.getOppositeFace() };
            default:
                throw new IllegalStateException("Invalid direction " + direction);
        }
    }

    /**
     * Get the {@link CustomImageSection} that has the
     * entity item frame ID in this image.
     *
     * @param frameId The frame ID to get the section for.
     * @return The section or {@code null} if the
     *         section is not found.
     */
    public CustomImageSection getSection(int frameId) {
        return this.sections.get(frameId);
    }

    /**
     * Get the {@link CustomImageSection} that has the
     * map ID for this image.
     *
     * @param mapId The map ID to get the section for.
     * @return The section or {@code null} if the
     *         section is not found.
     */
    public CustomImageSection getSectionByMap(int mapId) {

        for (CustomImageSection section : this.sections.values()) {

            if (section.getMapId() == mapId) {
                return section;
            }
        }

        return null;
    }

    /**
     * Show or hide this image for a player if they are within
     * 64 blocks or outside of 128 blocks of any of its sections.
     *
     * @param player The player to show the image to.
     * @param location The location of the player to measure the distance from.
     */
    public void refresh(Player player, Location location) {

        for (CustomImageSection section : this.sections.values()) {

            boolean sameWorld = location != null && section.getLocation().getWorld().equals(location.getWorld());
            if (sameWorld) {

                double distance = section.getLocation().distanceSquared(location);
                if (distance <= MapHelper.showDistance * MapHelper.showDistance) {
                    section.show(player);
                } else if (distance > MapHelper.hideDistance * MapHelper.hideDistance) {
                    section.hide(player);
                }
            } else {
                section.hide(player);
            }
        }
    }

    /**
     * Remove a player from this image so that it can be
     * refreshed for them in the future.
     *
     * @param player The player to remove from this image.
     * @param online If the player is online and the images
     *               should be hidden from them.
     */
    public void remove(Player player, boolean online) {

        for (CustomImageSection section : this.sections.values()) {

            if (online) {
                section.hide(player);
            } else {
                section.shown.remove(player.getUniqueId());
            }
        }
    }

    /**
     * Destroy all of the sections of this image and hide it
     * from all players that it has been shown to if they are
     * currently online.
     *
     * @return The players that the image was hidden from.
     */
    public Set<Player> destroy() {

        int sections = this.sections.size();
        if (sections != 0) {

            int index = 0;
            int[] ids = new int[sections];
            Set<Player> players = new HashSet<>(sections);
            for (CustomImageSection section : this.sections.values()) {
                ids[index++] = section.getFrameId();
                section.shown.stream().map(Bukkit::getPlayer)
                        .filter(Objects::nonNull).forEach(players::add);
            }

            for (Player player : players) {
                MapHelper.destroyMaps(player, ids);
            }

            this.sections.clear();
            return players;
        }

        return emptySet();
    }

    /**
     * Update this image to the new given {@link BufferedImage}.
     *
     * @param image The image to update to.
     * @param forcedX The width in frames to render at or {@code 0} to
     *                use the natural size of the image.
     * @param forcedY The height in frames to render at or {@code 0} to
     *                use the natural size of the image.
     */
    private void update(BufferedImage image, int forcedX, int forcedY) {

        int xSections = forcedX > 0 ? forcedX : Math.max(image.getWidth() / PIXELS_PER_FRAME, 1);
        int ySections = forcedY > 0 ? forcedY : Math.max(image.getHeight() / PIXELS_PER_FRAME, 1);
        BufferedImage scaled = resize(image, xSections, ySections);
        this.layOut(xSections, ySections, (x, y, loc, rotation) -> {

            BufferedImage cell = scaled.getSubimage(x * PIXELS_PER_FRAME, y * PIXELS_PER_FRAME,
                    PIXELS_PER_FRAME, PIXELS_PER_FRAME);
            CustomImageSection section = new CustomImageSection(loc, direction, rotation, cell);
            // Hashed the way repaint() hashes a frame's source, so that a first repaint
            // with the same pixels - an animated image's frame 0 among them - is
            // recognised and not quantised again.
            section.sourcePainted(new int[] { Arrays.hashCode(cell.getRGB(0, 0,
                    PIXELS_PER_FRAME, PIXELS_PER_FRAME, null, 0, PIXELS_PER_FRAME)) });
            return section;
        });
    }

    /** Makes the section for one cell of an image's grid. */
    private interface SectionFactory {

        /**
         * @param x The cell's column, from the left.
         * @param y The cell's row, from the top.
         * @param location Where the cell's item frame hangs.
         * @param rotation The rotation every section of this image shows its map at.
         * @return The section.
         */
        CustomImageSection create(int x, int y, Location location, int rotation);
    }

    /**
     * Replace every section of this image with a fresh grid of this size,
     * each made by the factory, and show it again to everyone it was shown
     * to.
     *
     * @param xSections The width in frames.
     * @param ySections The height in frames.
     * @param factory Makes the section for each cell.
     */
    private void layOut(int xSections, int ySections, SectionFactory factory) {

        int rotation;
        Set<Player> players = this.destroy();
        switch (direction) {
            case UP:
                rotation = (int) (LocationUtil.getDifference(BlockFace.SOUTH,
                        LocationUtil.getCardinalDirection(location).getOppositeFace()) / 90);
                break;
            case DOWN:
                rotation = (int) (LocationUtil.getDifference(
                        LocationUtil.getCardinalDirection(location).getOppositeFace(),
                        BlockFace.SOUTH) / 90);
                break;
            case NORTH:
            case SOUTH:
            case EAST:
            case WEST:
                rotation = 0;
                break;
            default:
                throw new IllegalStateException("Invalid direction " + direction);
        }

        this.xSections = xSections;
        this.ySections = ySections;
        BlockFace[] axes = axes(direction, location);
        BlockFace across = axes[0], down = axes[1];
        for (int x = 0; x < xSections; x++) {

            for (int y = 0; y < ySections; y++) {

                Location loc = location.clone().add(
                        across.getModX() * x + down.getModX() * y,
                        across.getModY() * x + down.getModY() * y,
                        across.getModZ() * x + down.getModZ() * y
                );
                CustomImageSection section = factory.create(x, y, loc, rotation);
                this.sections.put(section.getFrameId(), section);
            }
        }

        this.renders++;
        for (Player player : players) {
            this.refresh(player, player.getLocation());
        }
    }

    /**
     * Tell if this image or any of its sections
     * are within the specified range of a {@link Location}.
     *
     * @param location The location to test within range of.
     * @param range The range to test with.
     * @return If the location is in range of this image.
     */
    public boolean isInRange(Location location, int range) {

        if (!this.location.getWorld().equals(location.getWorld())) {
            return false;
        }

        int rangeSqrd = range * range;
        if (this.location.distanceSquared(location) <= rangeSqrd) {
            return true;
        }

        for (CustomImageSection section : this.sections.values()) {

            if (section.getLocation().distanceSquared(location) <= rangeSqrd) {
                return true;
            }
        }

        return false;
    }

    @Override
    public boolean equals(Object obj) {

        if (obj == this) {
            return true;
        }

        if (!(obj instanceof CustomImage)) {
            return false;
        }

        CustomImage image = (CustomImage) obj;
        return this.direction == image.direction &&
                this.imageName.equals(image.imageName) &&
                this.creator.equals(image.creator) &&
                this.location.equals(image.location);
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        out.defaultWriteObject();
        writeLocation(out, this.location);
    }

    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {

        in.defaultReadObject();
        this.location = readLocation(in);
        CustomImageSection[] sections = this.sections.values().toArray(new CustomImageSection[0]);
        this.sections.clear();
        for (CustomImageSection section : sections) {
            this.sections.put(section.getFrameId(), section);
        }
    }

    static void writeLocation(ObjectOutputStream out, Location location) throws IOException {
        out.writeObject(location.getWorld().getName());
        out.writeInt(location.getBlockX());
        out.writeInt(location.getBlockY());
        out.writeInt(location.getBlockZ());
        out.writeFloat(location.getYaw());
        out.writeFloat(location.getPitch());
    }

    static Location readLocation(ObjectInputStream in) throws IOException, ClassNotFoundException {

        String name = (String) in.readObject();
        World world = Bukkit.getWorld(name);
        checkState(world != null, "unknown world with ID %s", name);
        return new Location(
                world,
                in.readInt(), in.readInt(), in.readInt(),
                in.readFloat(), in.readFloat()
        );
    }

    private static BufferedImage resize(BufferedImage image, int xSections, int ySections) {

        int width = xSections * PIXELS_PER_FRAME;
        int height = ySections * PIXELS_PER_FRAME;
        if (image.getWidth() == width && image.getHeight() == height) {
            return image;
        }
        // Get a scaled version of the image
        Image img = image.getScaledInstance(width, height, Image.SCALE_SMOOTH);
        image = new BufferedImage(img.getWidth(null), img.getHeight(null), BufferedImage.TYPE_INT_ARGB);
        // Copy the image over to the new instance
        Graphics2D g2D = image.createGraphics();
        g2D.drawImage(img, 0, 0, null);
        g2D.dispose();
        return image;
    }
}
