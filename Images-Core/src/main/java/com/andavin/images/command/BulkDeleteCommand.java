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

import org.bukkit.entity.Player;

final class BulkDeleteCommand extends BaseCommand {

    private final DeleteCommand deleteCommand;

    BulkDeleteCommand(DeleteCommand deleteCommand) {
        super("bulkdelete", "images.command.delete");
        this.setAliases("bulkdel", "bulkremove", "lockdelete");
        this.setUsage("/image bulkdelete");
        this.setDesc("Repeatedly delete every right-clicked image; rerun /image bulkdelete to stop");
        this.deleteCommand = deleteCommand;
    }

    @Override
    public void execute(Player player, String label, String[] args) {

        if (this.deleteCommand.cancelActiveBulkDelete(player)) {
            return;
        }

        this.deleteCommand.beginDelete(player, true);
    }
}
