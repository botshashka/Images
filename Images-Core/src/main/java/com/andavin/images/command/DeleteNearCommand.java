package com.andavin.images.command;

import com.andavin.images.Images;
import com.andavin.images.image.CustomImage;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * @since July 05, 2020
 * @author Andavin
 */
final class DeleteNearCommand extends BaseCommand {

    DeleteNearCommand() {
        super("near", "images.command.delete.near");
        this.setAliases("n");
        this.setMinimumArgs(1);
        this.setUsage("/image delete near <range>");
        this.setDesc("Delete all images within a specified range");
    }

    @Override
    public void execute(Player player, String label, String[] args) {

        int range;
        try {
            range = Integer.parseInt(args[0]);
        } catch (NumberFormatException e) {
            player.sendMessage("§cInvalid range: §f" + args[0]);
            return;
        }

        if (range < 1) {
            player.sendMessage("§cRange must be at least 1");
            return;
        }

        Location location = player.getLocation();
        List<CustomImage> nearby = Images.getMatchingImages(image -> image.isInRange(location, range));
        List<CustomImage> images = nearby.stream().filter(ImageAccess::editable).collect(Collectors.toList());
        int kept = nearby.size() - images.size();
        if (kept > 0) {
            Set<String> owners = nearby.stream()
                    .filter(image -> !ImageAccess.editable(image))
                    .map(image -> Images.liveOwner(image).orElse("another plugin"))
                    .collect(Collectors.toCollection(TreeSet::new));
            player.sendMessage("§eLeft §f" + kept + "§e image(s) drawn by §f" + String.join(", ", owners) +
                    "§e; remove those through their plugin");
        }

        if (images.isEmpty()) {
            if (kept == 0) {
                player.sendMessage("§cNo images found in range of §f" + range);
            }
            return;
        }

        int success = 0;
        for (CustomImage image : images) {

            if (Images.removeImage(image)) {
                image.destroy();
                success++;
            }
        }

        if (success == images.size()) {
            player.sendMessage("§aSuccessfully deleted §f" + success + "§a images within §f" + range + " blocks");
        } else {

            player.sendMessage("§cFound §f" + images.size() + "§c nearby images");
            if (success > 0) {
                player.sendMessage("§cbut only §f" + success + "§c were successfully deleted");
            } else {
                player.sendMessage("§cbut there was an issue deleting them");
            }
        }
    }
}
