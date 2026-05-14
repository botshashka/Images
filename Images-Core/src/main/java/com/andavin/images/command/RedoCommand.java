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

import com.andavin.images.command.history.ReplaceHistory;
import com.andavin.images.command.history.ReplaceHistory.Snapshot;
import com.andavin.images.command.history.ReplaceHistory.Transaction;
import com.andavin.util.Scheduler;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * @since 2026
 * @author Andavin
 */
final class RedoCommand extends BaseCommand {

    RedoCommand() {
        super("redo", "images.command.redo");
        this.setUsage("/image redo");
        this.setDesc("Reapply the most recent /image replace you undid");
    }

    @Override
    public void execute(Player player, String label, String[] args) {

        Transaction tx = ReplaceHistory.popRedo(player);
        if (tx == null) {
            player.sendMessage("§cNothing to redo");
            return;
        }

        List<Snapshot> snapshots = tx.getSnapshots();
        player.sendMessage("§eRedoing §f" + snapshots.size() + "§e image(s)...");
        Scheduler.async(() -> UndoCommand.applyInverse(player, snapshots, false));
    }
}
