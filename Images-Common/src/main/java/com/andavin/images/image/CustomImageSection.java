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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static com.andavin.images.image.CustomImage.readLocation;
import static com.andavin.images.image.CustomImage.writeLocation;

/**
 * One item frame of an image, and the map it shows.
 * <p>
 * A section of an animated live image holds one picture per frame of the
 * animation. Frame 0 is the section's own map: it is what is stored, what
 * the BlueMap export mirrors and what a picked map copies. Every other
 * frame whose pixels differ from those before it gets a map of its own,
 * sent along with frame 0's whenever the section is shown, so switching
 * frames afterwards only tells the item frame to hold another map. Frames
 * with identical pixels share a map, so the parts of an animated image
 * that never change cost nothing to animate.
 *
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
     * Hash of the source pixels each frame was last painted from, or null until the
     * section has been painted at all. Compared before quantising a repaint's source: a
     * frame whose source matches one of these would quantise to exactly the pixels that
     * frame already holds.
     */
    private transient int[] sourceHashes;
    transient Set<UUID> shown = ConcurrentHashMap.newKeySet();
    /**
     * The map each frame of the animation shows, by frame; {@code null}
     * while the section shows one picture whatever the frame.
     */
    private transient int[] frameMaps;
    /**
     * The pixels of every map other than {@link #mapId} that some frame
     * shows. Never modified once stored, so they may be handed to a packet
     * without copying.
     */
    private transient Map<Integer, byte[]> otherMaps;
    /** Map IDs this section drew and no frame shows any more, kept to reuse. */
    private transient Deque<Integer> spareMaps;
    /** The map the item frame holds, on every client it is shown to. */
    private transient int holding;

    CustomImageSection(Location location, BlockFace direction, int rotation, BufferedImage image) {
        this(location, direction, rotation, MapHelper.getPixels(image));
    }

    /**
     * A section showing pixels already in map colors.
     *
     * @param pixels The 128x128 map colors, row by row; kept, not copied.
     */
    CustomImageSection(Location location, BlockFace direction, int rotation, byte[] pixels) {
        this.rotation = rotation;
        this.frameId = ID_COUNTER.getAndIncrement();
        this.mapId = MapHelper.getNextMapId(location.getWorld());
        this.holding = this.mapId;
        this.location = location;
        this.direction = direction;
        this.pixels = pixels;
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
     * Whether this section already holds what sources with these hashes would paint, frame
     * for frame.
     *
     * @param hashes The hash of each frame's source pixels, in frame order.
     * @return Whether the repaint can be skipped entirely.
     */
    synchronized boolean holdsSource(int[] hashes) {
        return this.sourceHashes != null && Arrays.equals(this.sourceHashes, hashes);
    }

    /**
     * The map pixels some frame was last painted with from a source with this hash, so that
     * a repaint need not quantise it again.
     *
     * @param hash The hash of the source pixels a repaint would quantise.
     * @return The pixels, never to be modified; or null where no frame came from that source.
     */
    synchronized byte[] paintedFrom(int hash) {

        if (this.sourceHashes == null) {
            return null;
        }

        for (int frame = 0; frame < this.sourceHashes.length; frame++) {

            if (this.sourceHashes[frame] != hash) {
                continue;
            }

            int map = this.frameMaps == null ? this.mapId
                    : this.frameMaps[frame % this.frameMaps.length];
            // Frame 0's map is written over in place by a repaint, so it is handed out as a
            // copy; every other map's pixels are never modified once stored.
            return map == this.mapId ? this.pixels.clone() : this.otherMaps.get(map);
        }

        return null;
    }

    /**
     * Record which source each frame of this section was painted from, once it has been.
     *
     * @param hashes The hash of each frame's source pixels, in frame order.
     */
    synchronized void sourcePainted(int[] hashes) {
        this.sourceHashes = hashes.clone();
    }

    /**
     * Forget which sources the frames were painted from, once they have been
     * painted from something else: a repaint from pixels in map colors has no
     * source to remember.
     */
    synchronized void forgetSource() {
        this.sourceHashes = null;
    }

    /**
     * Replace the pictures this section shows, one per frame of the
     * animation, and send whatever changed to everyone it is shown to.
     * <p>
     * The item frame and frame 0's map keep their IDs. A frame whose
     * pixels some map already holds keeps showing that map and costs
     * nothing; only maps whose pixels actually change are sent. Players
     * the section is not shown to get nothing now and every map when they
     * next come into range.
     * <p>
     * This does not move the item frame onto another map: which frame is
     * showing is the clock's business, and {@link #showFrame} applies it.
     *
     * @param frames The pixels of each frame, in the 128x128 layout that
     *               {@link MapHelper#getPixels} produces; at least one.
     * @return Whether any map's pixels changed and were sent.
     */
    synchronized boolean repaint(List<byte[]> frames) {

        Map<Integer, byte[]> send = new LinkedHashMap<>();
        if (!Arrays.equals(this.pixels, frames.get(0))) {
            System.arraycopy(frames.get(0), 0, this.pixels, 0, this.pixels.length);
            send.put(this.mapId, this.pixels.clone());
        }

        // Each distinct picture after frame 0 needs a map. One that some map
        // already holds keeps it, so reordering or adding frames resends
        // nothing that is already on the clients.
        int[] maps = new int[frames.size()];
        maps[0] = this.mapId;
        Map<Integer, byte[]> previous = this.otherMaps == null
                ? new LinkedHashMap<Integer, byte[]>() : new LinkedHashMap<>(this.otherMaps);
        Map<Integer, byte[]> others = new LinkedHashMap<>();
        List<Integer> unplaced = new ArrayList<>();
        for (int frame = 1; frame < frames.size(); frame++) {

            byte[] picture = frames.get(frame);
            int earlier = earlierFrame(frames, frame);
            if (earlier >= 0) {
                maps[frame] = maps[earlier];
                continue;
            }

            Integer held = mapHolding(previous, picture);
            if (held != null) {
                others.put(held, previous.remove(held));
                maps[frame] = held;
            } else {
                maps[frame] = -1;
                unplaced.add(frame);
            }
        }

        // The rest are new pictures: they take the maps no frame shows any
        // more before drawing fresh IDs, and their pixels must be sent.
        Deque<Integer> free = new ArrayDeque<>(previous.keySet());
        if (this.spareMaps != null) {
            free.addAll(this.spareMaps);
        }

        for (int frame : unplaced) {

            Integer spare = free.poll();
            int map = spare != null ? spare : MapHelper.getNextMapId(this.location.getWorld());
            byte[] picture = frames.get(frame).clone();
            others.put(map, picture);
            send.put(map, picture);
            maps[frame] = map;
        }

        boolean still = true;
        for (int map : maps) {
            still &= map == this.mapId;
        }

        this.frameMaps = still ? null : maps;
        this.otherMaps = others.isEmpty() ? null : others;
        this.spareMaps = free.isEmpty() ? null : free;
        // The frame may be holding a map no frame shows any more, or one just
        // handed to a different picture. Frame 0's map is always valid, so the
        // frame goes there until the clock picks the right one; show() relies
        // on the frame never holding a map this section has let go of.
        boolean release = this.holding != this.mapId
                && (this.otherMaps == null || !this.otherMaps.containsKey(this.holding)
                || send.containsKey(this.holding));
        if (release) {
            this.holding = this.mapId;
        }

        for (UUID id : this.shown) {

            Player player = Bukkit.getPlayer(id);
            if (player != null) {

                for (Map.Entry<Integer, byte[]> map : send.entrySet()) {
                    MapHelper.updateMap(player, map.getKey(), map.getValue());
                }

                if (release) {
                    MapHelper.showMap(player, this.frameId, this.mapId, this.location, this.direction);
                }
            }
        }

        return !send.isEmpty();
    }

    /** The first frame before this one with the same pixels, or -1. */
    private static int earlierFrame(List<byte[]> frames, int frame) {

        for (int earlier = 0; earlier < frame; earlier++) {

            if (Arrays.equals(frames.get(earlier), frames.get(frame))) {
                return earlier;
            }
        }

        return -1;
    }

    /** The map among these that already holds exactly this picture, or null. */
    private static Integer mapHolding(Map<Integer, byte[]> maps, byte[] picture) {

        for (Map.Entry<Integer, byte[]> map : maps.entrySet()) {

            if (Arrays.equals(map.getValue(), picture)) {
                return map.getKey();
            }
        }

        return null;
    }

    /**
     * Have the item frame hold this frame's map, on every client it is
     * shown to. Free when the frame already holds it, which is every frame
     * of a section whose part of the image does not change.
     *
     * @param frame The frame of the animation to show; taken modulo the
     *              number of frames this section holds.
     */
    synchronized void showFrame(int frame) {

        int target = this.frameMaps == null ? this.mapId
                : this.frameMaps[frame % this.frameMaps.length];
        if (target == this.holding) {
            return;
        }

        this.holding = target;
        for (UUID id : this.shown) {

            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                MapHelper.showMap(player, this.frameId, target, this.location, this.direction);
            }
        }
    }

    /**
     * Show this image section to the given player.
     *
     * @param player The player to show to.
     */
    public synchronized void show(Player player) {

        if (!this.shown.add(player.getUniqueId())) {
            return;
        }

        // The frame spawns holding whichever map is showing now, and every
        // other map an animation switches to is sent with it, so that no
        // switch ever has to wait for pixels.
        byte[] showing = this.holding == this.mapId ? this.getPixels() : this.otherMaps.get(this.holding);
        MapHelper.createMap(player, this.frameId, this.holding, this.location, this.direction, this.rotation, showing);
        if (this.holding != this.mapId) {
            MapHelper.updateMap(player, this.mapId, this.getPixels());
        }

        if (this.otherMaps != null) {

            for (Map.Entry<Integer, byte[]> map : this.otherMaps.entrySet()) {

                if (map.getKey() != this.holding) {
                    MapHelper.updateMap(player, map.getKey(), map.getValue());
                }
            }
        }
    }

    /**
     * Hide this image section from the given player.
     *
     * @param player The player to hide from.
     */
    public synchronized void hide(Player player) {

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
        this.holding = this.mapId;
        this.shown = ConcurrentHashMap.newKeySet();
    }
}
