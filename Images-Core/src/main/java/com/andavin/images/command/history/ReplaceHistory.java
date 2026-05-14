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
package com.andavin.images.command.history;

import com.andavin.images.image.CustomImage;
import org.bukkit.entity.Player;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * In-memory, per-player undo/redo history for {@code /image replace} plus the
 * pending-confirm slot used by the bulk-replace seatbelt prompt.
 */
public final class ReplaceHistory {

    public static final int CAPACITY = 20;
    public static final long PENDING_TTL_MILLIS = 30_000L;

    private static final Map<UUID, Deque<Transaction>> UNDO = new HashMap<>();
    private static final Map<UUID, Deque<Transaction>> REDO = new HashMap<>();
    private static final Map<UUID, PendingReplace> PENDING = new HashMap<>();

    private ReplaceHistory() {
    }

    /**
     * Record a freshly-completed replace as a new undo transaction. Clears the
     * redo stack — standard editor semantics: a new edit invalidates redo.
     */
    public static synchronized void recordTransaction(Player player, List<Snapshot> snapshots) {

        if (snapshots == null || snapshots.isEmpty()) {
            return;
        }

        push(UNDO, player.getUniqueId(), new Transaction(snapshots));
        REDO.remove(player.getUniqueId());
    }

    /**
     * Push a transaction directly onto the redo stack (used by {@code undo}).
     */
    public static synchronized void pushRedo(Player player, List<Snapshot> snapshots) {

        if (snapshots == null || snapshots.isEmpty()) {
            return;
        }

        push(REDO, player.getUniqueId(), new Transaction(snapshots));
    }

    /**
     * Push a transaction directly onto the undo stack without clearing redo
     * (used by {@code redo} so the inverse operation can be undone again).
     */
    public static synchronized void pushUndo(Player player, List<Snapshot> snapshots) {

        if (snapshots == null || snapshots.isEmpty()) {
            return;
        }

        push(UNDO, player.getUniqueId(), new Transaction(snapshots));
    }

    public static synchronized Transaction popUndo(Player player) {
        Deque<Transaction> stack = UNDO.get(player.getUniqueId());
        return stack == null ? null : stack.pollLast();
    }

    public static synchronized Transaction popRedo(Player player) {
        Deque<Transaction> stack = REDO.get(player.getUniqueId());
        return stack == null ? null : stack.pollLast();
    }

    public static synchronized int peekUndoSize(Player player) {
        Deque<Transaction> stack = UNDO.get(player.getUniqueId());
        return stack == null ? 0 : stack.size();
    }

    public static synchronized int peekRedoSize(Player player) {
        Deque<Transaction> stack = REDO.get(player.getUniqueId());
        return stack == null ? 0 : stack.size();
    }

    /**
     * Stash a pending bulk replace awaiting {@code /image confirm}. Overwrites
     * any prior pending for this player.
     */
    public static synchronized void setPending(Player player, String oldName, String newName) {
        PENDING.put(player.getUniqueId(),
                new PendingReplace(oldName, newName, System.currentTimeMillis()));
    }

    /**
     * Remove and return the player's pending replace, or {@code null} if there
     * is none or it has expired.
     */
    public static synchronized PendingReplace consumePending(Player player) {

        PendingReplace pending = PENDING.remove(player.getUniqueId());
        if (pending == null) {
            return null;
        }

        if (System.currentTimeMillis() - pending.timestamp > PENDING_TTL_MILLIS) {
            return null;
        }

        return pending;
    }

    private static void push(Map<UUID, Deque<Transaction>> stacks, UUID id, Transaction tx) {

        Deque<Transaction> stack = stacks.get(id);
        if (stack == null) {
            stack = new ArrayDeque<>();
            stacks.put(id, stack);
        }

        stack.addLast(tx);
        while (stack.size() > CAPACITY) {
            stack.pollFirst();
        }
    }

    /**
     * An atomic group of snapshots applied together — one replace command
     * produces one transaction. Snapshots are immutable; the list is
     * unmodifiable.
     */
    public static final class Transaction {

        private final List<Snapshot> snapshots;

        Transaction(List<Snapshot> snapshots) {
            this.snapshots = Collections.unmodifiableList(snapshots);
        }

        public List<Snapshot> getSnapshots() {
            return this.snapshots;
        }
    }

    /**
     * The information needed to roll one image back to a prior state: the
     * image itself plus the name to flip it to when the transaction is
     * applied.
     */
    public static final class Snapshot {

        private final CustomImage image;
        private final String nameToRestore;

        public Snapshot(CustomImage image, String nameToRestore) {
            this.image = image;
            this.nameToRestore = nameToRestore;
        }

        public CustomImage getImage() {
            return this.image;
        }

        public String getNameToRestore() {
            return this.nameToRestore;
        }
    }

    /**
     * A bulk replace awaiting {@code /image confirm}.
     */
    public static final class PendingReplace {

        private final String oldName;
        private final String newName;
        private final long timestamp;

        PendingReplace(String oldName, String newName, long timestamp) {
            this.oldName = oldName;
            this.newName = newName;
            this.timestamp = timestamp;
        }

        public String getOldName() {
            return this.oldName;
        }

        public String getNewName() {
            return this.newName;
        }

        public long getTimestamp() {
            return this.timestamp;
        }
    }
}
