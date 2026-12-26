package io.github.beddeak.invecat;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/** Save games belong to the default world. Never replace a failed load with a fresh game. */
final class StateFiles {
    private final Path file;
    private final UUID world;
    private final Logger logger;

    StateFiles(Path folder, UUID world, Logger logger) {
        this.file = folder.resolve("data.yml");
        this.world = world;
        this.logger = logger;
    }

    void load(Game game) throws IOException, InvalidConfigurationException {
        if (Files.notExists(file)) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        String source = Files.readString(file, StandardCharsets.UTF_8);
        yaml.loadFromString(source);
        boolean legacy = !yaml.contains("world");
        if (!legacy && !world.equals(uuid(yaml.getString("world", "")))) {
            Path archive = file.resolveSibling("data-old-" + System.currentTimeMillis() + ".yml");
            Files.move(file, archive);
            logger.info("기본 월드가 바뀌어 이전 진행 상태를 " + archive.getFileName() + "에 보관했습니다.");
            return;
        }
        Game.Phase phase = Game.Phase.valueOf(yaml.getString("phase", ""));
        if (phase != Game.Phase.IDLE) {
            validateProgress(yaml);
        }
        if (yaml.contains("format") && (yaml.getInt("format") != 2
                || (phase != Game.Phase.IDLE && !yaml.isString("session")))) {
            throw new IllegalArgumentException("지원하지 않는 저장 형식이거나 게임 번호가 누락되었습니다.");
        }
        game.load(yaml);
        if (phase != Game.Phase.IDLE && !yaml.contains("session")) {
            Path archive = file.resolveSibling("data-pre-1.0.1-" + UUID.randomUUID() + ".yml");
            AtomicFiles.write(archive, source);
            logger.warning("개인 백업이 없던 버전의 진행 상태를 보관했습니다. " + archive.getFileName());
        }
        if (legacy) {
            logger.warning("월드 식별자가 없는 구버전 data.yml을 현재 기본 월드에 연결합니다. "
                    + "이후 월드가 바뀌면 기존 게임은 별도 보관됩니다.");
            write(yaml);
        }
    }

    void write(YamlConfiguration yaml) throws IOException {
        yaml.set("world", world.toString());
        AtomicFiles.write(file, yaml.saveToString());
    }

    private static void validateProgress(YamlConfiguration yaml) {
        require(yaml.isBoolean("paused"), "paused");
        require(yaml.isInt("remaining") && yaml.getInt("remaining") >= 1
                && yaml.getInt("remaining") <= LockTimer.MAX_SECONDS, "remaining");
        require((yaml.isInt("elapsed") || yaml.isLong("elapsed")) && yaml.getLong("elapsed") >= 0, "elapsed");
        ConfigurationSection players = yaml.getConfigurationSection("players");
        require(players != null, "players");
        for (String key : players.getKeys(false)) {
            uuid(key);
            require(players.isString(key) && !players.getString(key, "").isBlank(), "players");
        }
        List<?> slots = yaml.getList("locked");
        require(slots != null && slots.size() <= SharedSlots.LOCKABLE, "locked");
        Set<Integer> locked = new HashSet<>();
        for (Object value : slots) {
            require(value instanceof Integer slot && validSlot(slot) && locked.add(slot), "locked");
        }
        int next = yaml.getInt("next-slot");
        require(yaml.isInt("next-slot") && (locked.size() == SharedSlots.LOCKABLE
                ? next == -1 : validSlot(next) && !locked.contains(next)), "next-slot");
    }

    private static boolean validSlot(int slot) {
        return slot >= 0 && slot < SharedSlots.SIZE && slot != SharedSlots.KEPT;
    }

    private static UUID uuid(String text) {
        UUID id = UUID.fromString(text);
        require(id.toString().equalsIgnoreCase(text), "UUID");
        return id;
    }

    static ItemStack[] readItems(YamlConfiguration yaml) {
        require(yaml.isString("items"), "items");
        byte[] bytes = ItemFrame.decode(yaml.getString("items"), SharedSlots.SIZE);

        ItemStack[] items = ItemStack.deserializeItemsFromBytes(bytes);
        require(items.length == SharedSlots.SIZE, "items");
        for (int slot : yaml.getIntegerList("locked")) {
            require(items[slot] == null || items[slot].isEmpty(), "items/locked");
        }
        return items;
    }

    private static void require(boolean valid, String key) {
        if (!valid) {
            throw new IllegalArgumentException("data.yml의 " + key + " 항목이 없거나 잘못되었습니다.");
        }
    }
}
