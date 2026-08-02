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
package com.andavin.images.command;

import com.andavin.images.Images;
import com.andavin.images.PacketListener.InteractType;
import com.andavin.images.command.session.CommandSession;
import com.andavin.images.command.session.CommandSession.SessionToken;
import com.andavin.images.data.DataManager;
import com.andavin.images.image.CustomImage;
import com.andavin.util.Logger;
import com.andavin.util.MinecraftVersion;
import com.andavin.util.Scheduler;
import org.apache.commons.lang.StringUtils;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerInteractEvent;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.andavin.images.image.CustomImage.UNKNOWN_CREATOR;
import static com.andavin.util.MinecraftVersion.v1_15;

/**
 * @since 2026
 * @author Andavin
 */
final class UpdateCommand extends BaseCommand implements Listener {

    static final String SESSION_NAME = "update";

    private final Map<UUID, SessionToken> updating = new HashMap<>();

    UpdateCommand() {
        super("update", "images.command.update");
        this.setAliases("refresh", "reload");
        this.setUsage("/image update [name]");
        this.setDesc("Re-read the source file and refresh signs in place");
        Bukkit.getPluginManager().registerEvents(this, Images.getInstance());
    }

    @Override
    public void execute(Player player, String label, String[] args) {

        if (args.length == 0) {
            this.beginClickFlow(player);
            return;
        }

        String name = args[0];
        List<CustomImage> matches = Images.getMatchingImages(
                img -> img.getImageName().equalsIgnoreCase(name));
        if (matches.isEmpty()) {
            player.sendMessage("§cNo placed images match§f " + name);
            return;
        }

        player.sendMessage("§eUpdating §f" + matches.size() + "§e image(s)...");
        Scheduler.async(() -> {

            int success = 0;
            int failed = 0;
            for (CustomImage image : matches) {

                if (!hasModifyPermission(player, image)) {
                    failed++;
                    continue;
                }

                if (refreshImage(player, image, image.getImageName())) {
                    success++;
                } else {
                    failed++;
                }
            }

            player.sendMessage("§aUpdated §f" + success + "§a image(s)" +
                    (failed > 0 ? "§7, §c" + failed + "§7 failed" : ""));
        });
    }

    @Override
    public void tabComplete(CommandSender sender, String[] args, List<String> completions) {

        if (args.length == 1) {
            completePlacedImageNames(args[0], completions);
        }
    }

    static void completePlacedImageNames(String prefix, List<String> out) {

        Set<String> names = new LinkedHashSet<>();
        for (CustomImage image : Images.getMatchingImages(img -> true)) {
            names.add(image.getImageName());
        }

        for (String name : names) {
            if (StringUtils.startsWithIgnoreCase(name, prefix)) {
                out.add(name.replace(' ', '_'));
            }
        }
    }

    private void beginClickFlow(Player player) {

        UUID id = player.getUniqueId();
        if (SESSION_NAME.equals(CommandSession.activeName(player))) {
            CommandSession.cancelActive(player);
            return;
        }

        String actionBar = MinecraftVersion.lessThan(v1_15)
                ? "§eRight Click to update§7 - §eLeft Click to cancel"
                : "§eRight Click to update§7 - §eRerun Command to cancel";

        SessionToken token = CommandSession.start(player, SESSION_NAME, actionBar, () -> {
            this.updating.remove(id);
            Images.removeListenerTask(id);
            player.sendMessage("§cUpdate cancelled");
        });
        this.updating.put(id, token);

        Images.addListenerTask(player, (clicker, image, section, action, hand) -> {

            if (action != InteractType.RIGHT_CLICK) {
                return;
            }

            SessionToken active = this.updating.remove(clicker.getUniqueId());
            if (active == null) {
                return;
            }

            if (!hasModifyPermission(clicker, image)) {
                CommandSession.end(active);
                return;
            }

            Scheduler.async(() -> refreshImage(clicker, image, image.getImageName()));
            CommandSession.end(active);
        });
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {

        switch (event.getAction()) {
            case LEFT_CLICK_AIR:
            case LEFT_CLICK_BLOCK:

                if (MinecraftVersion.lessThan(v1_15) &&
                        this.updating.containsKey(event.getPlayer().getUniqueId())) {
                    event.setCancelled(true);
                    CommandSession.cancelActive(event.getPlayer());
                }

                break;
        }
    }

    @EventHandler
    public void onAnimate(PlayerAnimationEvent event) {

        if (MinecraftVersion.lessThan(v1_15) &&
                this.updating.containsKey(event.getPlayer().getUniqueId())) {
            CommandSession.cancelActive(event.getPlayer());
        }
    }

    static boolean hasModifyPermission(Player player, CustomImage image) {

        if (image.getCreator().equals(UNKNOWN_CREATOR)) {
            return true;
        }

        if (!Images.getInstance().getConfig().getBoolean("permissions.creator-restricted")) {
            return true;
        }

        if (player.getUniqueId().equals(image.getCreator()) ||
                player.hasPermission("images.restricted.bypass")) {
            return true;
        }

        player.sendMessage("§cInsufficient permission to modify that image");
        return false;
    }

    /**
     * Re-read the given source name from disk and re-render the image in place.
     * Uses delete-then-save with id reset so SQL and File backends both end up
     * with exactly one stored copy.
     */
    static boolean refreshImage(Player player, CustomImage image, String sourceName) {

        File file;
        try {
            file = Images.findImageFile(sourceName);
        } catch (IllegalArgumentException e) {
            player.sendMessage("§cSource file not found§f " + sourceName);
            return false;
        }

        BufferedImage bi;
        try {
            bi = ImageIO.read(file);
        } catch (IOException e) {
            Logger.debug(e);
            player.sendMessage("§cFailed to read §f" + sourceName);
            return false;
        }

        if (bi == null) {
            player.sendMessage("§cInvalid image file§f " + sourceName);
            return false;
        }

        try {

            DataManager dm = Images.getDataManager();
            dm.delete(image);
            image.setId(-1);
            image.setImageName(sourceName);
            image.rerender(bi);
            dm.save(image);
            return true;

        } catch (Exception e) {
            Logger.severe(e);
            player.sendMessage("§cFailed to update §f" + sourceName);
            return false;
        }
    }
}
