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

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.map.MapView;

import java.awt.image.BufferedImage;

/**
 * @since September 20, 2019
 * @author Andavin
 */
public abstract class MapHelper implements Versioned {

    protected static boolean invisible = true;
    public static int showDistance = 64;
    public static int hideDistance = 128;
    private static final MapHelper BRIDGE = Versioned.getInstance(MapHelper.class);

    /**
     * Get the {@link MapView} for the given ID.
     *
     * @param id The ID of the map to get.
     * @return The map view.
     */
    public static MapView getMap(int id) {
        return BRIDGE.getWorldMap(id);
    }

    /**
     * Get the next available ID for maps in the given world.
     *
     * @param world The world to get the next ID for.
     * @return The next available ID.
     */
    public static int getNextMapId(World world) {
        return BRIDGE.nextMapId(world);
    }

    /**
     * Create and send a new map to the given player to be displayed
     * with the given information.
     *
     * @param player The player to display the map to.
     * @param frameId The ID of the item frame for the map.
     * @param mapId The ID of the map to display.
     * @param location The location to display the map at.
     * @param direction The direction to face the map.
     * @param rotation The rotation to put the map in the display at.
     * @param pixels The pixels to show on the map.
     */
    public static void createMap(Player player, int frameId, int mapId, Location location,
                                 BlockFace direction, int rotation, byte[] pixels) {
        BRIDGE.createMap(frameId, mapId, player, location, direction, rotation, pixels);
    }

    /**
     * Destroy all of the maps with the given IDs for
     * the item frames.
     *
     * @param player The player to destroy the maps for.
     * @param frameIds The IDs of the item frames to destroy.
     */
    public static void destroyMaps(Player player, int... frameIds) {
        BRIDGE.destroyMap(player, frameIds);
    }

    /**
     * Send new pixels for a map that the given player has already been
     * shown, leaving the item frame and the map ID untouched.
     * <p>
     * This is the repaint half of {@link #createMap}: one map data packet
     * and nothing else, so the frame entity is never destroyed and there
     * is no flicker while the content changes.
     *
     * @param player The player to send the new pixels to.
     * @param mapId The ID of the map to update.
     * @param pixels The pixels to show on the map.
     */
    public static void updateMap(Player player, int mapId, byte[] pixels) {
        BRIDGE.updateMapData(player, mapId, pixels);
    }

    /**
     * Point an item frame the player has already been shown at a
     * different map, without sending any pixels.
     * <p>
     * One entity data packet: the map's pixels must have reached the
     * player earlier, through {@link #createMap} or {@link #updateMap}.
     *
     * @param player The player whose view of the frame to change.
     * @param frameId The ID of the item frame.
     * @param mapId The ID of the map the frame should now hold.
     * @param location The location of the frame.
     * @param direction The direction the frame faces.
     */
    public static void showMap(Player player, int frameId, int mapId, Location location,
                               BlockFace direction) {
        BRIDGE.setFrameMap(player, frameId, mapId, location, direction);
    }

    /**
     * Transition the given {@link BufferedImage} into
     * bytes that each represent a pixel color.
     *
     * @param image The image to get pixels for.
     * @return The pixels for the image.
     */
    public static byte[] getPixels(BufferedImage image) {
        return BRIDGE.createPixels(image);
    }

    /**
     * Get the {@link MapView} for the given ID.
     *
     * @param id The ID of the map to get.
     * @return The map view.
     */
    protected abstract MapView getWorldMap(int id);

    /**
     * Get the next available ID for maps in the given world.
     *
     * @param world The world to get the next ID for.
     * @return The next available ID.
     */
    protected abstract int nextMapId(World world);

    /**
     * Create and send a new map to the given player to be displayed
     * with the given information.
     *
     * @param frameId The ID of the item frame for the map.
     * @param mapId The ID of the map to display.
     * @param player The player to display the map to.
     * @param location The location to display the map at.
     * @param direction The direction to face the map.
     * @param rotation The rotation to put the map in the display at.
     * @param pixels The pixels to show on the map.
     */
    protected abstract void createMap(int frameId, int mapId, Player player, Location location,
                                      BlockFace direction, int rotation, byte[] pixels);

    /**
     * Destroy all of the maps with the given IDs for
     * the item frames.
     *
     * @param player The player to destroy the maps for.
     * @param frameIds The IDs of the item frames to destroy.
     */
    protected abstract void destroyMap(Player player, int[] frameIds);

    /**
     * Transition the given {@link BufferedImage} into
     * bytes that each represent a pixel color.
     *
     * @param image The image to get pixels for.
     * @return The pixels for the image.
     */
    protected abstract byte[] createPixels(BufferedImage image);

    /**
     * Send new pixels for a map the player has already been shown,
     * without touching the item frame that holds it.
     * <p>
     * Not abstract: a version module that cannot do this refuses at run
     * time rather than breaking the build for every other one.
     *
     * @param player The player to send the new pixels to.
     * @param mapId The ID of the map to update.
     * @param pixels The pixels to show on the map.
     */
    protected void updateMapData(Player player, int mapId, byte[] pixels) {
        throw new UnsupportedOperationException(
                "repainting maps in place is not supported on this server version");
    }

    /**
     * Change which map an item frame the player was shown holds.
     * Not abstract, for the same reason as {@link #updateMapData}.
     *
     * @param player The player whose view of the frame to change.
     * @param frameId The ID of the item frame.
     * @param mapId The ID of the map the frame should now hold.
     * @param location The location of the frame.
     * @param direction The direction the frame faces.
     */
    protected void setFrameMap(Player player, int frameId, int mapId, Location location,
                               BlockFace direction) {
        throw new UnsupportedOperationException(
                "switching a frame's map is not supported on this server version");
    }
}
