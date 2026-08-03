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

import org.bukkit.map.MapPalette;

import java.awt.*;

/**
 * A lookup of the ARGB color for every possible map color byte so that
 * the pixels that are sent to players can be turned back into an image.
 *
 * @since August 03, 2026
 * @author Andavin
 */
final class MapColors {

    /**
     * The first four indices of the map palette are the transparent
     * ones; every color that is matched to a mostly transparent pixel
     * ends up as one of them.
     */
    private static final int TRANSPARENT_COLORS = 4;
    private static final int[] COLORS = new int[256];

    static {

        for (int i = TRANSPARENT_COLORS; i < COLORS.length; i++) {

            try {
                //noinspection deprecation
                COLORS[i] = MapPalette.getColor((byte) i).getRGB();
            } catch (IndexOutOfBoundsException e) {
                // Not a color on this version of the server; the palette
                // has grown over time and the unused indices simply do
                // not render, so leave it fully transparent
                COLORS[i] = 0;
            }
        }
    }

    /**
     * The ARGB color of every map color byte, indexed by the unsigned value
     * of the byte. Must not be modified.
     * <p>
     * Every entry is either fully transparent or fully opaque, which is what
     * makes these colors valid premultiplied values as well as straight ones.
     */
    static int[] palette() {
        return COLORS;
    }

    private MapColors() {
    }
}
