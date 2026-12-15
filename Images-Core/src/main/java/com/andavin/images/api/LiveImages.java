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

import java.awt.image.BufferedImage;
import java.util.Set;

/**
 * Images that another plugin owns and keeps painted.
 * <p>
 * A live image is rendered by its owner from data that owner holds, so
 * this plugin never stores its pixels: it is registered again, with fresh
 * content, every time the owning plugin starts. In exchange it can be
 * {@link #repaint repainted} in place — the item frames and map IDs stay,
 * and only the map pixels that actually changed are sent, to the players
 * currently shown them.
 * <p>
 * Every image belongs to the {@link Plugin} that created it. Names are
 * scoped to that owner, so two plugins may both use the name {@code "1"}
 * without colliding, and everything an owner registered is despawned when
 * that owner disables — including a crash or a {@code /reload}, which no
 * amount of care in the owner's own {@code onDisable} would survive.
 * <p>
 * <b>Call these on the server's main thread.</b> Creating an image spawns
 * item frames and reads the player list; removing one despawns them. Only
 * the rendering that produces the {@link BufferedImage} is safe to do off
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
     * Create a live image and show it to everyone in range.
     * <p>
     * The image's size in frames is taken from the pixels: a 128x512
     * image is one frame wide and four tall, hanging down and across
     * from the given location by the same layout rules as any other
     * image. A name this owner has already registered is replaced,
     * frames and all, which is what re-registering on startup wants.
     *
     * @param owner The plugin the image belongs to.
     * @param name The owner's unique name for this image.
     * @param location The top left block of the image.
     * @param direction The direction the image faces, out of the wall.
     * @param image The initial content; width and height should be
     *              multiples of 128 pixels.
     */
    void create(Plugin owner, String name, Location location, BlockFace direction,
                BufferedImage image);

    /**
     * Repaint a live image in place.
     *
     * @param owner The plugin the image belongs to.
     * @param name The name the image was created under.
     * @param image The new content, at the same size.
     * @return Whether the name is registered; a repaint that changed
     *         no pixels still answers {@code true}.
     */
    boolean repaint(Plugin owner, String name, BufferedImage image);

    /**
     * Remove a live image, despawning it for everyone shown it.
     *
     * @param owner The plugin the image belongs to.
     * @param name The name the image was created under.
     * @return Whether the name was registered.
     */
    boolean remove(Plugin owner, String name);

    /**
     * @param owner The plugin the image belongs to.
     * @param name The name to look for.
     * @return Whether this owner has an image under this name.
     */
    boolean exists(Plugin owner, String name);

    /**
     * @param owner The plugin to list the images of.
     * @return The names this owner currently has registered.
     */
    Set<String> names(Plugin owner);
}
