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
import com.andavin.util.MinecraftVersion;
import com.andavin.util.Scheduler;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerInteractEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static com.andavin.images.image.CustomImage.UNKNOWN_CREATOR;
import static com.andavin.util.MinecraftVersion.v1_15;

/**
 * @since February 14, 2018
 * @author Andavin
 */
final class DeleteCommand extends BaseCommand implements Listener {

    static final String SESSION_NAME = "delete";
    static final String BULK_SESSION_NAME = "delete-bulk";

    private final Map<UUID, Entry> deleting = new HashMap<>();

    DeleteCommand() {
        super("delete", "images.command.delete");
        this.setAliases("del", "remove", "unload");
        this.setUsage("/image delete");
        this.setDesc("Delete an existing image by clicking on it");
        this.addChild(new DeleteNearCommand());
        Bukkit.getPluginManager().registerEvents(this, Images.getInstance());
    }

    @Override
    public void execute(Player player, String label, String[] args) {

        String active = CommandSession.activeName(player);
        if (SESSION_NAME.equals(active) || BULK_SESSION_NAME.equals(active)) {
            CommandSession.cancelActive(player);
            return;
        }

        this.beginDelete(player, false);
    }

    void beginDelete(Player player, boolean locked) {

        UUID id = player.getUniqueId();
        String prefix = locked ? "§eRight Click to delete (locked)§7 - " : "§eRight Click to delete§7 - ";
        String verb = locked ? "stop" : "cancel";
        String actionBar = MinecraftVersion.lessThan(v1_15)
                ? prefix + "§eLeft Click to " + verb
                : prefix + "§eRerun Command to " + verb;
        String cancelMessage = locked ? "§cBulk delete stopped" : "§cDeletion cancelled";

        SessionToken token = CommandSession.start(player,
                locked ? BULK_SESSION_NAME : SESSION_NAME,
                actionBar,
                () -> {
                    this.deleting.remove(id);
                    Images.removeListenerTask(id);
                    player.sendMessage(cancelMessage);
                });

        this.deleting.put(id, new Entry(locked, token));
        this.addDeleteListener(player);
    }

    /**
     * Toggle off an in-progress bulk-delete session for {@code player}, if
     * any. Returns true when a bulk-delete session existed and was cancelled.
     */
    boolean cancelActiveBulkDelete(Player player) {

        if (BULK_SESSION_NAME.equals(CommandSession.activeName(player))) {
            CommandSession.cancelActive(player);
            return true;
        }

        return false;
    }

    private void addDeleteListener(Player player) {

        Images.addListenerTask(player, (clicker, image, section, action, hand) -> {

            UUID id = clicker.getUniqueId();
            Entry entry = this.deleting.get(id);
            if (entry == null) {
                return;
            }

            if (!image.getCreator().equals(UNKNOWN_CREATOR) &&
                    Images.getInstance().getConfig().getBoolean("permissions.creator-restricted")) {

                if (!clicker.getUniqueId().equals(image.getCreator()) &&
                        !clicker.hasPermission("images.restricted.bypass")) {
                    clicker.sendMessage("§cInsufficient permission to modify that image");
                    if (entry.locked) {
                        this.addDeleteListener(clicker);
                    }
                    return;
                }
            }

            if (action == InteractType.RIGHT_CLICK) {

                Scheduler.async(() -> {

                    Entry current = this.deleting.get(id);
                    if (current == null) {
                        return;
                    }

                    boolean removed = Images.removeImage(image);
                    if (removed) {
                        image.destroy();
                        clicker.sendMessage("§aImage successfully deleted");
                    } else {
                        clicker.sendMessage("§cFailed to delete image");
                    }

                    if (current.locked) {
                        this.addDeleteListener(clicker);
                    } else {
                        this.deleting.remove(id);
                        CommandSession.end(current.token);
                    }
                });
            } else if (entry.locked) {
                this.addDeleteListener(clicker);
            }
        });
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {

        switch (event.getAction()) {
            case LEFT_CLICK_AIR:
            case LEFT_CLICK_BLOCK:

                if (MinecraftVersion.lessThan(v1_15) &&
                        this.deleting.containsKey(event.getPlayer().getUniqueId())) {
                    event.setCancelled(true);
                    CommandSession.cancelActive(event.getPlayer());
                }

                break;
        }
    }

    @EventHandler
    public void onAnimate(PlayerAnimationEvent event) {

        if (MinecraftVersion.lessThan(v1_15) &&
                this.deleting.containsKey(event.getPlayer().getUniqueId())) {
            CommandSession.cancelActive(event.getPlayer());
        }
    }

    private static final class Entry {

        final boolean locked;
        final SessionToken token;

        Entry(boolean locked, SessionToken token) {
            this.locked = locked;
            this.token = token;
        }
    }
}
