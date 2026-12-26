package io.github.beddeak.invecat;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Base64;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Level;

/** One durable original per player, independent of the active game and of data.yml. */
final class PersonalBackups {
    private final InveCatPlugin plugin;
    private final Path folder;

    PersonalBackups(InveCatPlugin plugin) {
        this.plugin = plugin;
        folder = plugin.getDataFolder().toPath().resolve("originals")
                .resolve(Bukkit.getWorlds().getFirst().getUID().toString());
    }

    private Path file(Player player) {
        return folder.resolve(player.getUniqueId() + ".yml");
    }

    private YamlConfiguration read(Player player) throws Exception {
        YamlConfiguration data = new YamlConfiguration();
        data.load(file(player).toFile());
        if (!player.getUniqueId().toString().equals(data.getString("owner"))
                || !data.isString("session") || data.getInt("version") != 1) {
            throw new IllegalArgumentException("백업의 소유자·버전·게임 번호를 확인하세요.");
        }
        UUID.fromString(data.getString("session"));
        return data;
    }

    boolean pending(Player player) {
        return !Files.notExists(file(player));
    }

    /** Spectators sitting out a new game may still have an original from an earlier one. */
    boolean restoreOlder(Player player, UUID active) {
        if (!pending(player)) { return true; }
        try {
            return active.toString().equals(read(player).getString("session")) || restore(player);
        } catch (Exception e) {
            error(player, "복원", e);
            return false;
        }
    }

    /** Finish an older session first. A reconnect must never back up a shared or lobby copy. */
    boolean protect(Player player, UUID session, Settings settings) {
        if (player.isDead()) { return false; }
        try {
            if (pending(player)) {
                YamlConfiguration previous = read(player);
                if (session.toString().equals(previous.getString("session"))) {
                    validate(previous, player);
                    return true;
                }
                if (!restore(player)) { return false; }
            }
            player.closeInventory();
            YamlConfiguration data = new YamlConfiguration();
            data.set("version", 1);
            data.set("owner", player.getUniqueId().toString());
            data.set("session", session.toString());
            data.set("held", player.getInventory().getHeldItemSlot());
            data.set("items", Base64.getEncoder().encodeToString(
                    ItemStack.serializeItemsAsBytes(player.getInventory().getContents())));
            validate(data, player);
            AtomicFiles.write(file(player), data.saveToString());
            return true;
        } catch (Exception e) {
            error(player, "백업", e);
            return false;
        }
    }

    /** Replace, never add. Retain the file until Paper has saved the restored player. */
    boolean restore(Player player) {
        if (!pending(player)) { return true; }
        if (player.isDead()) { return false; }
        try {
            YamlConfiguration data = read(player);
            ItemStack[] contents = validate(data, player);
            player.closeInventory();
            player.getInventory().setContents(contents);
            player.getInventory().setHeldItemSlot(data.getInt("held"));
            player.saveData();
            Files.delete(file(player));
            return true;
        } catch (Exception e) {
            error(player, "복원", e);
            return false;
        }
    }

    private ItemStack[] validate(YamlConfiguration data, Player player) {
        if (!data.isInt("held") || data.getInt("held") < 0 || data.getInt("held") > 8) {
            throw new IllegalArgumentException("핫바 번호 오류");
        }
        int size = player.getInventory().getContents().length;
        return ItemStack.deserializeItemsFromBytes(ItemFrame.decode(data.getString("items"), size));
    }

    private void error(Player player, String action, Exception e) {
        plugin.getLogger().log(Level.SEVERE, player.getName() + " 개인 물품 " + action
                + " 실패. 백업을 삭제하지 마세요. " + file(player), e);
        player.sendMessage("개인 물품 " + action + "에 실패했습니다. 관리자에게 알려 주세요.");
    }
}
