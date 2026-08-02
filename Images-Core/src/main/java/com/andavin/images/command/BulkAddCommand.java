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

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;

final class BulkAddCommand extends BaseCommand {

    private final CreateCommand createCommand;

    BulkAddCommand(CreateCommand createCommand) {
        super("bulkadd", "images.command.create");
        this.setAliases("bulkcreate", "lockadd");
        this.setMinimumArgs(1);
        this.setUsage("/image bulkadd <image name | URL> [scale percent]");
        this.setDesc("Repeatedly place the same image on every right-click; left-click to stop");
        this.createCommand = createCommand;
    }

    @Override
    public void execute(Player player, String label, String[] args) {

        if (this.createCommand.cancelActiveBulkAdd(player)) {
            return;
        }

        this.createCommand.beginCreate(player, args, true);
    }

    @Override
    public void tabComplete(CommandSender sender, String[] args, List<String> completions) {
        this.createCommand.tabComplete(sender, args, completions);
    }
}
