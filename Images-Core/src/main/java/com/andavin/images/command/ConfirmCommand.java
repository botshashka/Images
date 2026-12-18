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
import com.andavin.images.command.history.ReplaceHistory.PendingReplace;
import com.andavin.images.image.CustomImage;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * @since 2026
 * @author Andavin
 */
final class ConfirmCommand extends BaseCommand {

    ConfirmCommand() {
        super("confirm", "images.command.replace");
        this.setUsage("/image confirm");
        this.setDesc("Confirm a pending bulk /image replace");
    }

    @Override
    public void execute(Player player, String label, String[] args) {

        PendingReplace pending = ReplaceHistory.consumePending(player);
        if (pending == null) {
            player.sendMessage("§cNo pending action, or it expired");
            return;
        }

        // re-validate: the source file or matching images may have changed during the TTL window
        if (!ReplaceCommand.verifyFileExists(player, pending.getNewName())) {
            return;
        }

        List<CustomImage> matches = Images.getMatchingImages(
                img -> ImageAccess.editable(img) &&
                        img.getImageName().equalsIgnoreCase(pending.getOldName()));
        if (matches.isEmpty()) {
            player.sendMessage("§cNo placed images match§f " + pending.getOldName());
            return;
        }

        ReplaceCommand.executeReplace(player, pending.getNewName(), matches);
    }
}
