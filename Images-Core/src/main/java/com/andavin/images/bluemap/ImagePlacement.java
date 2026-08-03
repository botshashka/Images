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
import com.andavin.images.image.CustomImageSection;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;

/**
 * A single {@link CustomImage} flattened into the quad that represents it in
 * the world along with the pixels to texture that quad with.
 * <p>
 * The quad is anchored at the top left corner of the image and spans
 * {@link #across} for its width and {@link #down} for its height, which
 * mirrors exactly how the sections of the image are laid out in the world.
 *
 * @since August 03, 2026
 * @author Andavin
 */
final class ImagePlacement {

    /**
     * The distance from the center of the block it occupies at which an item
     * frame renders its face; taken from the vanilla hanging entity placement
     * so that the quad lines up with the frames the players actually see.
     */
    private static final double FRAME_OFFSET = 0.46875;

    final String name;
    final int width, height;
    /**
     * The world position of the top left corner of the image.
     */
    final double[] origin;
    /**
     * Unit vectors along the pixel X and Y axes of the image. Their cross
     * product points into the image, which is what makes the front face of
     * the quad the side the image is visible from.
     */
    final double[] across, down;
    final BufferedImage texture;

    private ImagePlacement(String name, int width, int height, double[] origin,
                           double[] across, double[] down, BufferedImage texture) {
        this.name = name;
        this.width = width;
        this.height = height;
        this.origin = origin;
        this.across = across;
        this.down = down;
        this.texture = texture;
    }

    /**
     * Flatten the given {@link CustomImage} into the quad and texture
     * that represent it.
     *
     * @param image The image to flatten.
     * @param resolution The width and height, in pixels, to render each
     *                   frame of the image at.
     * @return The placement or {@code null} if the image has no sections
     *         to render.
     */
    static ImagePlacement of(CustomImage image, int resolution) {

        int width = image.getFrameWidth(), height = image.getFrameHeight();
        if (width <= 0 || height <= 0) {
            return null;
        }

        Location anchor = image.getLocation();
        BlockFace[] axes = image.axes();
        BufferedImage texture = texture(image, anchor, axes, width, height, resolution);
        if (texture == null) {
            return null;
        }

        double[] origin = origin(image.getDirection(), axes[0], axes[1], anchor);
        return new ImagePlacement(image.getImageName(), width, height, origin,
                vector(axes[0]), vector(axes[1]), texture);
    }

    /**
     * The world position of the top left corner of an image.
     * <p>
     * The face of an item frame sits {@link #FRAME_OFFSET} from the center of
     * the block it occupies, on the opposite side from the one it faces, and
     * the map it holds covers that entire face. So the corner of the image is
     * that far off the center of its first section and then half a block back
     * along both of the axes the image is laid out on.
     *
     * @param direction The direction the image faces.
     * @param across The direction the pixel X axis of the image runs along.
     * @param down The direction the pixel Y axis of the image runs along.
     * @param anchor The location of the first section of the image.
     * @return The position of the top left corner of the image.
     */
    static double[] origin(BlockFace direction, BlockFace across, BlockFace down, Location anchor) {
        return new double[] {
                anchor.getBlockX() + 0.5 - direction.getModX() * FRAME_OFFSET
                        - (across.getModX() + down.getModX()) * 0.5,
                anchor.getBlockY() + 0.5 - direction.getModY() * FRAME_OFFSET
                        - (across.getModY() + down.getModY()) * 0.5,
                anchor.getBlockZ() + 0.5 - direction.getModZ() * FRAME_OFFSET
                        - (across.getModZ() + down.getModZ()) * 0.5
        };
    }

    /**
     * Reassemble the pixels that are sent to players into a single image.
     * <p>
     * The sections hold the exact colors that are rendered in game, so this
     * is used rather than the source file: it always matches what is actually
     * placed in the world and does not depend on the source file still
     * existing or still being the same image.
     */
    private static BufferedImage texture(CustomImage image, Location anchor, BlockFace[] axes,
                                         int width, int height, int resolution) {

        BlockFace across = axes[0], down = axes[1];
        BufferedImage full = new BufferedImage(width * resolution,
                height * resolution, BufferedImage.TYPE_INT_ARGB_PRE);
        int[] palette = MapColors.palette();
        // The map colors are all either fully transparent or fully opaque, so
        // they are already valid premultiplied values and can be written into
        // the raster directly rather than converted a pixel at a time
        int[] target = data(full);
        int frame = CustomImage.PIXELS_PER_FRAME;
        boolean scaled = resolution != frame;
        BufferedImage buffer = scaled ?
                new BufferedImage(frame, frame, BufferedImage.TYPE_INT_ARGB_PRE) : null;
        Graphics2D graphics = null;
        boolean any = false;
        for (CustomImageSection section : image.getSections()) {

            Location location = section.getLocation();
            int x = location.getBlockX() - anchor.getBlockX();
            int y = location.getBlockY() - anchor.getBlockY();
            int z = location.getBlockZ() - anchor.getBlockZ();
            int column = x * across.getModX() + y * across.getModY() + z * across.getModZ();
            int row = x * down.getModX() + y * down.getModY() + z * down.getModZ();
            if (column < 0 || row < 0 || column >= width || row >= height) {
                continue;
            }

            if (scaled) {

                section.writeColors(data(buffer), 0, frame, palette);
                if (graphics == null) {
                    graphics = scaling(full);
                }

                int left = column * resolution, top = row * resolution;
                graphics.drawImage(buffer, left, top, left + resolution, top + resolution,
                        0, 0, frame, frame, null);
            } else {
                section.writeColors(target, row * resolution * full.getWidth()
                        + column * resolution, full.getWidth(), palette);
            }

            any = true;
        }

        if (graphics != null) {
            graphics.dispose();
        }

        return any ? full : null;
    }

    /**
     * The backing array of an image created here, which is always one
     * {@code int} per pixel.
     */
    private static int[] data(BufferedImage image) {
        return ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
    }

    private static Graphics2D scaling(BufferedImage image) {

        Graphics2D graphics = image.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_QUALITY);
        return graphics;
    }

    static BufferedImage scale(BufferedImage image, int width, int height) {

        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D graphics = scaling(scaled);
        graphics.drawImage(image, 0, 0, width, height, null);
        graphics.dispose();
        return scaled;
    }

    private static double[] vector(BlockFace face) {
        return new double[] { face.getModX(), face.getModY(), face.getModZ() };
    }
}
