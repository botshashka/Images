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
package com.andavin.images.api;

import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Set;

/**
 * Images that another plugin owns and keeps painted.
 * <p>
 * A live image is rendered by its owner from data that owner holds, so
 * this plugin never stores its pixels: it is registered again, with fresh
 * content, every time the owning plugin starts. In exchange it can be
 * {@link #repaintQuantised repainted} in place — the item frames and map IDs stay,
 * and only the map pixels that actually changed are sent, to the players
 * currently shown them.
 * <p>
 * A live image may also be an animation: several pictures of the same
 * size, shown in turn. Each picture reaches a player once, when the image
 * comes into their range; stepping to the next frame afterwards only tells
 * the item frames which map to hold, a few bytes however large the image.
 * Every animation steps on one clock, so two animations with the same
 * timing change frame together, and a player walking up mid-cycle sees the
 * frame that is showing for everyone else.
 * <p>
 * Every image belongs to the {@link Plugin} that created it. Names are
 * scoped to that owner, so two plugins may both use the name {@code "1"}
 * without colliding, and everything an owner registered is despawned when
 * that owner disables — including a crash or a {@code /reload}, which no
 * amount of care in the owner's own {@code onDisable} would survive.
 * <p>
 * <b>Call these on the server's main thread.</b> Creating an image spawns
 * item frames and reads the player list; removing one despawns them. Only
 * the rendering and quantising that produce the pixels are safe to do off
 * the main thread.
 * <p>
 * Obtained through the Bukkit {@code ServicesManager}:
 * <pre>
 * LiveImages images = Bukkit.getServicesManager().load(LiveImages.class);
 * </pre>
 *
 * @since August 30, 2026
 */
public interface LiveImages {

    /**
     * Create a live image and show it to everyone in range, from pictures
     * already in map colors.
     * <p>
     * The caller does the quantising. That is the expensive part of showing
     * a picture on a map - a palette match per pixel - and the only part
     * that needs nothing from the server, so an owner rendering off the main
     * thread does it there too, and leaves the main thread only the item
     * frames and the packets.
     * <p>
     * The pixels are the map's palette indices, row by row, as
     * {@link org.bukkit.map.MapPalette#imageToBytes} produces them: each
     * frame {@code width * 128} pixels across and {@code height * 128} down.
     * The image hangs down and across from the given location by the same
     * layout rules as any other image. A name this owner has already
     * registered is replaced, frames and all, which is what re-registering on
     * startup wants. A single frame is a still image.
     *
     * @param owner The plugin the image belongs to.
     * @param name The owner's unique name for this image.
     * @param location The top left block of the image.
     * @param direction The direction the image faces, out of the wall.
     * @param width The width of the image in frames; at least 1.
     * @param height The height of the image in frames; at least 1.
     * @param frames The map colors of the pictures to show in turn; at
     *               least one, all of the size given.
     * @param ticksPerFrame How many ticks each frame shows for; at least 1
     *                      when there is more than one frame.
     */
    void createQuantised(Plugin owner, String name, Location location, BlockFace direction,
                         int width, int height, List<byte[]> frames, int ticksPerFrame);

    /**
     * Repaint a live image in place from pictures already in map colors,
     * as an animation or, with a single frame, a still image.
     * <p>
     * Each frame is cut into its sections and compared with what those
     * sections hold, and only maps whose pixels changed are sent, to the
     * players currently shown them. The frame count and timing may differ
     * from what the image showed before, in either direction; the item
     * frames stay where they are. The pixels are laid out as
     * {@link #createQuantised} takes them, at the image's size.
     *
     * @param owner The plugin the image belongs to.
     * @param name The name the image was created under.
     * @param frames The map colors of the pictures to show in turn, at the
     *               image's size; at least one.
     * @param ticksPerFrame How many ticks each frame shows for; at least 1
     *                      when there is more than one frame.
     * @return Whether the name is registered; a repaint that changed no
     *         pixels still answers {@code true}.
     */
    boolean repaintQuantised(Plugin owner, String name, List<byte[]> frames, int ticksPerFrame);

    /**
     * Remove a live image, despawning it for everyone shown it.
     *
     * @param owner The plugin the image belongs to.
     * @param name The name the image was created under.
     * @return Whether the name was registered.
     */
    boolean remove(Plugin owner, String name);

    /**
     * @param owner The plugin to list the images of.
     * @return The names this owner currently has registered.
     */
    Set<String> names(Plugin owner);
}
