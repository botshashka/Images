package com.andavin.images.command;

import com.andavin.images.Images;
import com.andavin.images.image.CustomImage;
import org.bukkit.entity.Player;

import static com.andavin.images.image.CustomImage.UNKNOWN_CREATOR;

/**
 * Who may change a placed image through the image commands.
 * <p>
 * A {@link CustomImage#isLive() live} image belongs to the plugin that
 * draws it. Deleting, updating or replacing it here would last only until
 * that plugin paints it again, and meanwhile the plugin and this one would
 * disagree about what is on the wall. So every command leaves live images
 * alone and points to their owner instead.
 */
final class ImageAccess {

    private ImageAccess() {
    }

    /**
     * Whether the image commands may act on the given image at all: false
     * for a live image, whatever the player's permissions.
     *
     * @param image The image to check.
     * @return Whether the image is the commands' to change.
     */
    static boolean editable(CustomImage image) {
        return !image.isLive();
    }

    /**
     * Whether the player may change the given image, telling them why not
     * when they may not.
     *
     * @param player The player changing the image.
     * @param image The image to change.
     * @return Whether the change may go ahead.
     */
    static boolean mayModify(Player player, CustomImage image) {

        if (!editable(image)) {
            player.sendMessage(ownedMessage(image));
            return false;
        }

        if (image.getCreator().equals(UNKNOWN_CREATOR) ||
                !Images.getInstance().getConfig().getBoolean("permissions.creator-restricted") ||
                player.getUniqueId().equals(image.getCreator()) ||
                player.hasPermission("images.restricted.bypass")) {
            return true;
        }

        player.sendMessage("§cInsufficient permission to modify that image");
        return false;
    }

    /**
     * The message for a player who tried to change a live image.
     *
     * @param image The live image.
     * @return The message, naming the owning plugin.
     */
    static String ownedMessage(CustomImage image) {
        String owner = Images.liveOwner(image).orElse("another plugin");
        return "§cThat image is drawn by §f" + owner + "§c, which would only put it back. " +
                "Remove or change it through §f" + owner + "§c instead.";
    }
}
