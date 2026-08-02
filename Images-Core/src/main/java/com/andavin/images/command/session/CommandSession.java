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
package com.andavin.images.command.session;

import com.andavin.images.Images;
import com.andavin.util.ActionBarUtil;
import com.andavin.util.Scheduler;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Per-player registry that enforces the "only one interactive command pending
 * at a time" invariant and owns the action-bar prompt loop. Whenever a new
 * interactive subcommand begins a click-flow it calls {@link #start} which
 * preempts any prior session — invoking its {@code onCancel} callback so the
 * previous command can clean up its own state and notify the player.
 */
public final class CommandSession implements Listener {

    private static final Map<UUID, Active> ACTIVE = new HashMap<>();
    private static final CommandSession INSTANCE = new CommandSession();

    private CommandSession() {
    }

    /**
     * Register the singleton as a Bukkit listener. Idempotent across plugin
     * reloads because Bukkit attaches listeners to the supplied plugin and
     * clears them when the plugin disables.
     */
    public static void init() {
        Bukkit.getPluginManager().registerEvents(INSTANCE, Images.getInstance());
    }

    /**
     * Begin a new interactive session for {@code player}, preempting any
     * existing one. The returned token identifies this session and must be
     * passed to {@link #end} when the flow naturally completes or is cancelled
     * via a command-specific path (left-click, attack animation, etc.).
     *
     * @param player     The player owning the session.
     * @param name       A short identifier (e.g. {@code "create"}) used by
     *                   commands that need to detect whether their own bulk
     *                   session is the active one.
     * @param actionBar  The text shown on the player's action bar every second
     *                   while the session is active.
     * @param onCancel   Callback that runs when the session is preempted, the
     *                   player disconnects, or any other code calls
     *                   {@link #cancelActive(Player)}. Must clean up the
     *                   command's own state and send the user-visible
     *                   cancellation message.
     */
    public static SessionToken start(Player player,
                                     String name,
                                     String actionBar,
                                     Runnable onCancel) {

        UUID id = player.getUniqueId();
        SessionToken token = new SessionToken(id, name);
        Active previous;
        synchronized (ACTIVE) {
            previous = ACTIVE.put(id, new Active(token, onCancel));
        }

        if (previous != null) {
            previous.onCancel.run();
        }

        Scheduler.repeatAsyncWhile(
                () -> ActionBarUtil.sendActionBar(player, actionBar),
                5L, 20L, () -> isActive(token));
        return token;
    }

    /**
     * Release the slot if it still holds {@code token}. Safe to call from
     * within a cancellation callback: if the session was already preempted,
     * the slot now holds a newer token and this call is a no-op.
     */
    public static void end(SessionToken token) {

        if (token == null) {
            return;
        }

        synchronized (ACTIVE) {
            Active current = ACTIVE.get(token.id);
            if (current != null && current.token == token) {
                ACTIVE.remove(token.id);
            }
        }
    }

    /**
     * @return whether the slot for the token's player still holds this exact
     *         token. False once the session has been preempted or ended.
     */
    public static boolean isActive(SessionToken token) {

        if (token == null) {
            return false;
        }

        synchronized (ACTIVE) {
            Active current = ACTIVE.get(token.id);
            return current != null && current.token == token;
        }
    }

    /**
     * @return the name supplied to {@link #start} for the player's active
     *         session, or {@code null} if none is active.
     */
    public static String activeName(Player player) {

        synchronized (ACTIVE) {
            Active current = ACTIVE.get(player.getUniqueId());
            return current == null ? null : current.token.name;
        }
    }

    /**
     * Cancel the active session for {@code player}, if any. Runs the
     * registered onCancel callback.
     *
     * @return whether a session was active and cancelled.
     */
    public static boolean cancelActive(Player player) {

        Active previous;
        synchronized (ACTIVE) {
            previous = ACTIVE.remove(player.getUniqueId());
        }

        if (previous == null) {
            return false;
        }

        previous.onCancel.run();
        return true;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancelActive(event.getPlayer());
    }

    public static final class SessionToken {

        final UUID id;
        final String name;

        SessionToken(UUID id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private static final class Active {

        final SessionToken token;
        final Runnable onCancel;

        Active(SessionToken token, Runnable onCancel) {
            this.token = token;
            this.onCancel = onCancel;
        }
    }
}
