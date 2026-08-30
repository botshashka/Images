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

import com.andavin.images.Images;
import com.andavin.images.image.CustomImage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;

import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The {@link LiveImages} service: a name to image map over the same
 * storage every other image lives in, minus the database.
 * <p>
 * Live images sit in the main image list so that visibility refreshes,
 * click handling and the BlueMap export all treat them exactly like a
 * placed image; the only difference is the {@link CustomImage#isLive()}
 * flag, which keeps them out of the database.
 *
 * @since August 30, 2026
 */
public final class LiveImageRegistry implements LiveImages {

    private final Map<String, CustomImage> byName = new HashMap<>();

    @Override
    public synchronized void create(String name, Location location, BlockFace direction,
                                    BufferedImage image) {

        this.remove(name);
        CustomImage created = new CustomImage("live:" + name, location, direction, image);
        created.setLive(true);
        this.byName.put(name, created);
        Images.addLiveImage(created);
        for (Player player : Bukkit.getOnlinePlayers()) {
            created.refresh(player, player.getLocation());
        }
    }

    @Override
    public synchronized boolean repaint(String name, BufferedImage image) {

        CustomImage existing = this.byName.get(name);
        if (existing == null) {
            return false;
        }

        existing.repaint(image);
        return true;
    }

    @Override
    public synchronized boolean remove(String name) {

        CustomImage existing = this.byName.remove(name);
        if (existing == null) {
            return false;
        }

        Images.removeImage(existing);
        return true;
    }

    @Override
    public synchronized boolean exists(String name) {
        return this.byName.containsKey(name);
    }

    @Override
    public synchronized Set<String> names() {
        return new HashSet<>(this.byName.keySet());
    }
}
