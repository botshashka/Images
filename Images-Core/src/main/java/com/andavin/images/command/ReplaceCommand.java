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
import com.andavin.images.command.history.ReplaceHistory;
import com.andavin.images.command.history.ReplaceHistory.Snapshot;
import com.andavin.images.command.session.CommandSession;
import com.andavin.images.command.session.CommandSession.SessionToken;
import com.andavin.images.image.CustomImage;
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
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.andavin.util.MinecraftVersion.v1_15;

/**
 * @since 2026
 * @author Andavin
 */
final class ReplaceCommand extends BaseCommand implements Listener {

    static final int CONFIRM_THRESHOLD = 5;
    static final String SESSION_NAME = "replace";

    private final Map<UUID, Pending> replacing = new HashMap<>();

    ReplaceCommand() {
        super("replace", "images.command.replace");
        this.setAliases("swap");
        this.setMinimumArgs(1);
        this.setUsage("/image replace <newName> | <oldName> <newName>");
        this.setDesc("Replace placed images with a different source file");
        Bukkit.getPluginManager().registerEvents(this, Images.getInstance());
    }

    @Override
    public void execute(Player player, String label, String[] args) {

        if (args.length == 1) {
            this.beginClickFlow(player, args[0]);
            return;
        }

        String oldName = args[0];
        String newName = args[1];

        if (!verifyFileExists(player, newName)) {
            return;
        }

        List<CustomImage> matches = Images.getMatchingImages(
                img -> ImageAccess.editable(img) && img.getImageName().equalsIgnoreCase(oldName));
        if (matches.isEmpty()) {
            player.sendMessage("§cNo placed images match§f " + oldName);
            return;
        }

        if (matches.size() > CONFIRM_THRESHOLD) {
            ReplaceHistory.setPending(player, oldName, newName);
            player.sendMessage("§eThis will affect §f" + matches.size() + "§e signs. " +
                    "Run §f/image confirm§e within 30 seconds to proceed.");
            return;
        }

        executeReplace(player, newName, matches);
    }

    /**
     * Run the by-name replace loop and record a transaction so the change can
     * be undone. Visible to {@link ConfirmCommand} so the confirm path reuses
     * exactly the same execution as a direct under-threshold replace.
     */
    static void executeReplace(Player player, String newName, List<CustomImage> matches) {

        player.sendMessage("§eReplacing §f" + matches.size() + "§e image(s)...");
        Scheduler.async(() -> {

            int success = 0;
            int failed = 0;
            List<Snapshot> snapshots = new ArrayList<>();
            for (CustomImage image : matches) {

                if (!ImageAccess.mayModify(player, image)) {
                    failed++;
                    continue;
                }

                String previousName = image.getImageName();
                if (UpdateCommand.refreshImage(player, image, newName)) {
                    snapshots.add(new Snapshot(image, previousName));
                    success++;
                } else {
                    failed++;
                }
            }

            ReplaceHistory.recordTransaction(player, snapshots);

            player.sendMessage("§aReplaced §f" + success + "§a image(s)" +
                    (failed > 0 ? "§7, §c" + failed + "§7 failed" : ""));
        });
    }

    static boolean verifyFileExists(Player player, String name) {

        File file;
        try {
            file = Images.findImageFile(name);
        } catch (IllegalArgumentException e) {
            file = null;
        }

        if (file == null || !file.isFile()) {
            player.sendMessage("§cSource file not found§f " + name);
            return false;
        }

        return true;
    }

    @Override
    public void tabComplete(CommandSender sender, String[] args, List<String> completions) {

        if (args.length == 1) {
            UpdateCommand.completePlacedImageNames(args[0], completions);
        } else if (args.length == 2) {

            Images.getImageFiles().forEach(file -> {

                String name = file.getName();
                if (StringUtils.startsWithIgnoreCase(name, args[1])) {
                    completions.add(name.replace(' ', '_'));
                }
            });
        }
    }

    private void beginClickFlow(Player player, String newName) {

        UUID id = player.getUniqueId();
        if (SESSION_NAME.equals(CommandSession.activeName(player))) {
            CommandSession.cancelActive(player);
            return;
        }

        if (!verifyFileExists(player, newName)) {
            return;
        }

        String actionBar = MinecraftVersion.lessThan(v1_15)
                ? "§eRight Click to replace§7 - §eLeft Click to cancel"
                : "§eRight Click to replace§7 - §eRerun Command to cancel";

        SessionToken token = CommandSession.start(player, SESSION_NAME, actionBar, () -> {
            this.replacing.remove(id);
            Images.removeListenerTask(id);
            player.sendMessage("§cReplace cancelled");
        });
        this.replacing.put(id, new Pending(newName, token));

        Images.addListenerTask(player, (clicker, image, section, action, hand) -> {

            if (action != InteractType.RIGHT_CLICK) {
                return;
            }

            Pending pending = this.replacing.remove(clicker.getUniqueId());
            if (pending == null) {
                return;
            }

            if (!ImageAccess.mayModify(clicker, image)) {
                CommandSession.end(pending.token);
                return;
            }

            String previousName = image.getImageName();
            CommandSession.end(pending.token);
            Scheduler.async(() -> {

                if (UpdateCommand.refreshImage(clicker, image, pending.newName)) {
                    ReplaceHistory.recordTransaction(clicker,
                            Collections.singletonList(new Snapshot(image, previousName)));
                }
            });
        });
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {

        switch (event.getAction()) {
            case LEFT_CLICK_AIR:
            case LEFT_CLICK_BLOCK:

                if (MinecraftVersion.lessThan(v1_15) &&
                        this.replacing.containsKey(event.getPlayer().getUniqueId())) {
                    event.setCancelled(true);
                    CommandSession.cancelActive(event.getPlayer());
                }

                break;
        }
    }

    @EventHandler
    public void onAnimate(PlayerAnimationEvent event) {

        if (MinecraftVersion.lessThan(v1_15) &&
                this.replacing.containsKey(event.getPlayer().getUniqueId())) {
            CommandSession.cancelActive(event.getPlayer());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        // CommandSession itself drops the active slot; this handler exists only
        // to clear ReplaceHistory's undo/redo/pending stacks, which live
        // outside the session.
        ReplaceHistory.clear(event.getPlayer().getUniqueId());
    }

    private static final class Pending {

        final String newName;
        final SessionToken token;

        Pending(String newName, SessionToken token) {
            this.newName = newName;
            this.token = token;
        }
    }
}
