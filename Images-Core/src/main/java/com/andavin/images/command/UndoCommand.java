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
import com.andavin.images.command.history.ReplaceHistory;
import com.andavin.images.command.history.ReplaceHistory.Snapshot;
import com.andavin.images.command.history.ReplaceHistory.Transaction;
import com.andavin.images.image.CustomImage;
import com.andavin.util.Scheduler;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * @since 2026
 * @author Andavin
 */
final class UndoCommand extends BaseCommand {

    UndoCommand() {
        super("undo", "images.command.undo");
        this.setAliases("revert");
        this.setUsage("/image undo");
        this.setDesc("Roll back the most recent /image replace you ran");
    }

    @Override
    public void execute(Player player, String label, String[] args) {

        Transaction tx = ReplaceHistory.popUndo(player);
        if (tx == null) {
            player.sendMessage("§cNothing to undo");
            return;
        }

        List<Snapshot> snapshots = tx.getSnapshots();
        player.sendMessage("§eUndoing §f" + snapshots.size() + "§e image(s)...");
        Scheduler.async(() -> applyInverse(player, snapshots, true));
    }

    /**
     * Roll back the given snapshots, capturing each image's current name as
     * we go so the inverse can be pushed onto the opposite stack.
     *
     * @param toRedo when true the captured inverse goes onto the redo stack
     *               (we're undoing); when false it goes onto the undo stack
     *               (we're redoing).
     */
    static void applyInverse(Player player, List<Snapshot> snapshots, boolean toRedo) {

        Set<CustomImage> tracked = Collections.newSetFromMap(new IdentityHashMap<>());
        tracked.addAll(Images.getMatchingImages(img -> true));

        int success = 0;
        int failed = 0;
        int skipped = 0;
        List<Snapshot> inverse = new ArrayList<>();
        for (Snapshot snapshot : snapshots) {

            CustomImage image = snapshot.getImage();
            if (!tracked.contains(image)) {
                skipped++;
                continue;
            }

            if (!UpdateCommand.hasModifyPermission(player, image)) {
                failed++;
                continue;
            }

            String currentName = image.getImageName();
            if (UpdateCommand.refreshImage(player, image, snapshot.getNameToRestore())) {
                inverse.add(new Snapshot(image, currentName));
                success++;
            } else {
                failed++;
            }
        }

        if (toRedo) {
            ReplaceHistory.pushRedo(player, inverse);
        } else {
            ReplaceHistory.pushUndo(player, inverse);
        }

        StringBuilder summary = new StringBuilder("§a")
                .append(toRedo ? "Undone §f" : "Redone §f")
                .append(success)
                .append("§a image(s)");
        if (failed > 0) {
            summary.append("§7, §c").append(failed).append("§7 failed");
        }
        if (skipped > 0) {
            summary.append("§7, §e").append(skipped).append("§7 skipped (deleted)");
        }
        player.sendMessage(summary.toString());
    }
}
