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
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static com.andavin.images.image.CustomImage.readLocation;
import static com.andavin.images.image.CustomImage.writeLocation;

/**
 * @since September 20, 2019
 * @author Andavin
 */
public class CustomImageSection implements Serializable {

    private static final long serialVersionUID = 572225588300845874L;

    /**
     * The starting ID of the item frames.
     */
    public static final int DEFAULT_STARTING_ID = Integer.MAX_VALUE / 4;
    private static final AtomicInteger ID_COUNTER = new AtomicInteger(DEFAULT_STARTING_ID);

    private final byte[] pixels;
    private final BlockFace direction;
    private final int rotation;

    private transient Location location;
    private transient int frameId, mapId; // Should not be
    /**
     * Hash of the source pixels this section was last painted from, or null until it has
     * been painted at all. Compared before quantising a repaint's source: matching it means
     * the palette pass would produce exactly the pixels already held.
     */
    private transient Integer sourceHash;
    transient Set<UUID> shown = ConcurrentHashMap.newKeySet();

    CustomImageSection(Location location, BlockFace direction, int rotation, BufferedImage image) {
        this.rotation = rotation;
        this.frameId = ID_COUNTER.getAndIncrement();
        this.mapId = MapHelper.getNextMapId(location.getWorld());
        this.location = location;
        this.direction = direction;
        this.pixels = MapHelper.getPixels(image);
    }

    /**
     * Get the ID of the item frame that this section
     * of the image is located in.
     *
     * @return The frame ID.
     */
    public int getFrameId() {
        return frameId;
    }

    /**
     * Get the ID of the map that is located within the
     * the item frame.
     *
     * @return The map ID.
     */
    public int getMapId() {
        return mapId;
    }

    /**
     * Get the {@link Location} of this item frame section.
     *
     * @return The frame location.
     */
    public Location getLocation() {
        return location;
    }

    /**
     * Get the direction that this image section is facing.
     *
     * @return The direction.
     */
    public BlockFace getDirection() {
        return direction;
    }

    /**
     * Get the amount of rotation that this section is within
     * it's own space (0-8).
     *
     * @return The rotation.
     */
    public int getRotation() {
        return rotation;
    }

    /**
     * Get a copy of the pixel color array for
     * this image section.
     *
     * @return The pixels.
     */
    public synchronized byte[] getPixels() {
        return pixels.clone();
    }

    /**
     * Write the pixels of this section into the given array, translating
     * each map color through the given palette.
     * <p>
     * This exists so that anything mirroring the rendered pixels can read
     * them without {@link #getPixels() copying} all 16KB of them first.
     *
     * @param destination The array to write the colors into.
     * @param offset The index to write the first row at.
     * @param stride The number of entries per row of the destination.
     * @param palette The colors to translate each map color byte through.
     */
    public synchronized void writeColors(int[] destination, int offset, int stride, int[] palette) {

        for (int row = 0; row < CustomImage.PIXELS_PER_FRAME; row++) {

            int source = row * CustomImage.PIXELS_PER_FRAME;
            int target = offset + row * stride;
            for (int column = 0; column < CustomImage.PIXELS_PER_FRAME; column++) {
                destination[target + column] = palette[this.pixels[source + column] & 0xFF];
            }
        }
    }

    /**
     * Replace this section's pixels and resend them to everyone the
     * section is currently shown to.
     * <p>
     * The frame and map IDs stay exactly as they are: the only packet
     * sent is the map data itself, and only when the pixels actually
     * differ. Players the section is not shown to get nothing and see
     * the new content when they next come into range.
     *
     * @param newPixels The pixels to repaint with; the same 128x128
     *                  layout that {@link MapHelper#getPixels} produces.
     * @return Whether anything changed and was sent.
     */
    /**
     * Whether this section already holds what source pixels with this hash would paint.
     *
     * @param hash The hash of the source pixels a repaint would quantise.
     * @return Whether the quantising can be skipped entirely.
     */
    boolean holdsSource(int hash) {
        return this.sourceHash != null && this.sourceHash == hash;
    }

    /**
     * Record which source this section was painted from, once it has been.
     *
     * @param hash The hash of the source pixels just painted.
     */
    void sourcePainted(int hash) {
        this.sourceHash = hash;
    }

    boolean repaint(byte[] newPixels) {

        byte[] snapshot;
        synchronized (this) {

            if (Arrays.equals(this.pixels, newPixels)) {
                return false;
            }

            System.arraycopy(newPixels, 0, this.pixels, 0, this.pixels.length);
            snapshot = this.pixels.clone();
        }

        for (UUID id : this.shown) {

            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                MapHelper.updateMap(player, this.mapId, snapshot);
            }
        }

        return true;
    }

    /**
     * Show this image section to the given player.
     *
     * @param player The player to show to.
     */
    public void show(Player player) {

        if (this.shown.add(player.getUniqueId())) {
            MapHelper.createMap(player, this.frameId, this.mapId, this.location, this.direction, this.rotation, this.getPixels());
        }
    }

    /**
     * Hide this image section from the given player.
     *
     * @param player The player to hide from.
     */
    public void hide(Player player) {

        if (this.shown.remove(player.getUniqueId())) {
            MapHelper.destroyMaps(player, this.frameId);
        }
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        out.defaultWriteObject();
        writeLocation(out, this.location);
    }

    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();
        this.location = readLocation(in);
        this.frameId = ID_COUNTER.getAndIncrement();
        this.mapId = MapHelper.getNextMapId(location.getWorld());
        this.shown = ConcurrentHashMap.newKeySet();
    }
}
