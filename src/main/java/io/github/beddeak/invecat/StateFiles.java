package io.github.beddeak.invecat;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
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
        yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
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
        game.load(yaml);
        if (legacy) {
            logger.warning("월드 식별자가 없는 구버전 data.yml을 현재 기본 월드에 연결합니다. "
                    + "이후 월드가 바뀌면 기존 게임은 별도 보관됩니다.");
            write(yaml);
        }
    }

    void write(YamlConfiguration yaml) throws IOException {
        yaml.set("world", world.toString());
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "data-", ".tmp");
        try {
            Files.writeString(temp, yaml.saveToString(), StandardCharsets.UTF_8,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.SYNC);
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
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
        byte[] bytes = Base64.getDecoder().decode(yaml.getString("items", ""));
        // Paper 26.3 allocates its arrays directly from the lengths in the stream.
        // Validate the v1 frame before asking Paper to deserialize individual stacks.
        ByteBuffer frame = ByteBuffer.wrap(bytes);
        require(frame.remaining() >= 5 && frame.get() == 1 && frame.getInt() == SharedSlots.SIZE, "items");
        for (int slot = 0; slot < SharedSlots.SIZE; slot++) {
            require(frame.remaining() >= Integer.BYTES, "items");
            int length = frame.getInt();
            require(length >= 0 && length <= frame.remaining(), "items");
            frame.position(frame.position() + length);
        }
        require(!frame.hasRemaining(), "items");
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
