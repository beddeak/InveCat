package io.github.beddeak.invecat;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.PlayerInventory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Every participant shares one inventory, and one slot disappears for good every interval until only hotbar slot 1 is left. */
final class Game {

    enum Phase { IDLE, RUNNING, CLEARED }

    private static final SharedSlots.Stacks<ItemStack> ITEMS = new SharedSlots.Stacks<>() {
        @Override
        public boolean similar(ItemStack a, ItemStack b) {
            return a.isSimilar(b);
        }

        @Override
        public int amount(ItemStack stack) {
            return stack.getAmount();
        }

        @Override
        public int max(ItemStack stack) {
            return stack.getMaxStackSize();
        }

        @Override
        public ItemStack withAmount(ItemStack stack, int amount) {
            return stack.asQuantity(amount);
        }
    };
    private static final Title.Times LOCK_TIMES = Title.Times.times(Duration.ofMillis(100), Duration.ofMillis(2500), Duration.ofMillis(500));
    private static final Title.Times COUNTDOWN_TIMES = Title.Times.times(Duration.ZERO, Duration.ofMillis(900), Duration.ofMillis(200));
    private static final Sound TICK_SOUND = Sound.sound(Key.key("block.note_block.hat"), Sound.Source.MASTER, 1f, 1.4f);
    private static final Sound WARN_SOUND = Sound.sound(Key.key("block.note_block.bell"), Sound.Source.MASTER, 1f, 1f);
    private static final Sound LOCK_SOUND = Sound.sound(Key.key("block.anvil.land"), Sound.Source.MASTER, 0.7f, 1.2f);
    private static final Sound UNLOCK_SOUND = Sound.sound(Key.key("block.amethyst_block.chime"), Sound.Source.MASTER, 1f, 1f);
    private static final Sound START_SOUND = Sound.sound(Key.key("block.beacon.activate"), Sound.Source.MASTER, 1f, 1f);
    /** Slots 36-40. */
    private static final List<String> ARMOR_NAMES = List.of("신발", "바지", "상의", "투구", "왼손");
    private static final int WARN_AT = 60;
    private static final int SAVE_EVERY = 60;

    private final InveCatPlugin plugin;
    private final PersonalBackups originals;
    private UUID session = UUID.randomUUID();
    private final Set<UUID> blocked = new java.util.HashSet<>();
    private final LockedItem lockedItem;
    private final LinkedInventory storage = LinkedInventory.create();
    private final SharedSlots<ItemStack> shared;
    private final LockTimer timer;
    private final Credits credits;
    private final Random random = new Random();
    private final Map<UUID, String> players = new LinkedHashMap<>();
    private final BossBar bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
    private Phase phase = Phase.IDLE;
    private int nextSlot = -1;
    private long elapsed;
    private String finisher;
    private int sinceSave;

    Game(InveCatPlugin plugin) {
        this.plugin = plugin;
        this.originals = new PersonalBackups(plugin);
        this.lockedItem = new LockedItem(plugin);
        this.shared = new SharedSlots<>(ITEMS, storage, lockedItem.item());
        this.timer = new LockTimer(plugin.settings().lockSeconds());
        this.credits = new Credits(plugin);
    }

    LockedItem lockedItem() {
        return lockedItem;
    }

    LockTimer timer() {
        return timer;
    }

    Phase phase() {
        return phase;
    }

    int openCount() {
        return shared.openCount();
    }

    List<Integer> lockedSlots() {
        return shared.lockedSlots();
    }

    int nextSlot() {
        return nextSlot;
    }

    long elapsed() {
        return elapsed;
    }

    boolean plays(Player player) {
        return !blocked.contains(player.getUniqueId()) && plugin.settings().gameModes().contains(player.getGameMode());
    }

    List<Player> participants() {
        List<Player> list = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.isDead() && plays(player)) {
                list.add(player);
            }
        }
        return list;
    }

    /** Returns an error message, or null when the game started. */
    String start() {
        if (phase == Phase.RUNNING) {
            return "이미 진행 중입니다. 처음부터 하려면 stop 후 다시 start 하세요.";
        }
        blocked.clear();
        session = UUID.randomUUID();
        List<Player> prepared = new ArrayList<>();
        for (Player player : participants()) {
            if (!originals.protect(player, session, plugin.settings())) {
                prepared.forEach(originals::restore);
                return "개인 물품을 안전하게 저장하지 못해 시작을 취소했습니다. 서버 로그를 확인하세요.";
            }
            prepared.add(player);
        }
        credits.cancel();
        shared.reset();
        players.clear();
        elapsed = 0;
        finisher = null;
        phase = Phase.RUNNING;
        timer.setInterval(plugin.settings().lockSeconds());
        timer.start();
        nextSlot = shared.pickNext(random, plugin.settings().hotbarLast());
        if (!plugin.saveState()) {
            phase = Phase.IDLE;
            timer.stop();
            prepared.forEach(originals::restore);
            return "게임 파일 저장에 실패해 시작을 취소했습니다.";
        }
        for (Player player : prepared) {
            link(player);

            AttributeInstance maxHealth = player.getAttribute(Attribute.MAX_HEALTH);
            player.setHealth(maxHealth == null ? 20 : maxHealth.getValue());
            player.setFoodLevel(20);
            player.setSaturation(5f);
        }
        Bukkit.getServer().showTitle(Title.title(Component.text("인벤토리 공유 시작!", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text(LockTimer.words(timer.interval()) + "마다 한 칸씩 사라집니다 · 목표: 엔더 드래곤", NamedTextColor.YELLOW),
                LOCK_TIMES));
        Bukkit.getServer().playSound(START_SOUND);
        broadcast(Component.text("게임 시작! 모두 인벤토리 하나를 같이 씁니다. " + LockTimer.words(timer.interval())
                + "마다 한 칸씩 사라지고, 엔더 드래곤을 잡으면 클리어입니다.", NamedTextColor.GREEN));
        if (participants().isEmpty()) {
            broadcast(Component.text("지금은 참가자가 없습니다. 서바이벌·모험 모드인 사람이 들어오면 타이머가 돌아갑니다.", NamedTextColor.GRAY));
        }
        plugin.saveState();
        updateBar();
        return null;
    }

    /** Commit the end before returning originals, so a failed write cannot silently reopen a finished game. */
    boolean stop() {
        if (phase == Phase.IDLE) { return true; }
        if (phase == Phase.RUNNING && !finish(Phase.IDLE)) { return false; }
        if (phase == Phase.CLEARED) {
            phase = Phase.IDLE;
            if (!plugin.saveState()) { phase = Phase.CLEARED; return false; }
        }
        timer.stop();
        credits.cancel();
        players.clear();
        shared.reset();
        finisher = null;
        nextSlot = -1;
        updateBar();
        return true;
    }

    boolean pause() {
        if (phase != Phase.RUNNING || !timer.pause()) {
            return false;
        }
        plugin.saveState();
        updateBar();
        return true;
    }

    boolean resume() {
        if (phase != Phase.RUNNING || !timer.resume()) {
            return false;
        }
        plugin.saveState();
        updateBar();
        return true;
    }

    /** Only repair membership and barrier markers. There are no per-player item copies to merge. */
    void sync() {
        if (phase != Phase.RUNNING) {
            return;
        }
        Player first = null;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.isDead()) {
                continue;
            }
            boolean linked = storage.linked(player);
            if (plays(player)) {
                if (!linked) {
                    attach(player);
                }
                if (first == null && storage.linked(player)) {
                    first = player;
                }
            } else if (linked) {
                leave(player);
            }
        }
        if (first != null && shared.openCount() < SharedSlots.SIZE) {
            repairMarkers(first);
        }
    }

    /** A command or another plugin can put a real item on top of a locked marker. */
    private void repairMarkers(Player at) {
        PlayerInventory inventory = at.getInventory();
        for (int slot = 0; slot < SharedSlots.SIZE; slot++) {
            ItemStack current = inventory.getItem(slot);
            if (shared.isLocked(slot)) {
                if (!lockedItem.is(current)) {
                    ItemStack displaced = current == null || current.isEmpty() ? null : current.clone();
                    shared.set(slot, null);
                    if (displaced != null) {
                        ItemStack excess = shared.insert(displaced);
                        if (excess != null) {
                            drop(at, excess);
                        }
                    }
                }
            } else if (lockedItem.is(current)) {
                shared.set(slot, null);
            }
        }
    }

    void checkNextSlot() {
        if (phase == Phase.RUNNING && !shared.validNext(nextSlot, plugin.settings().hotbarLast())) {
            nextSlot = shared.pickNext(random, plugin.settings().hotbarLast());
        }
    }

    /** Called once per second: the lock timer, warnings, boss bar and autosave. */
    void tickSecond() {
        if (phase == Phase.RUNNING && !timer.paused()) {
            List<Player> online = participants();
            if (!online.isEmpty()) {
                elapsed++;
                if (shared.lockableCount() > 0) {
                    if (timer.tick()) {
                        lock(1);
                    } else {
                        warn(timer.remaining());
                    }
                }
            }
        }
        updateBar();
        if (phase == Phase.RUNNING && ++sinceSave >= SAVE_EVERY) {
            plugin.saveState();
        }
    }

    /** Locks up to {@code count} slots right now and returns how many disappeared. */
    int lock(int count) {
        if (phase != Phase.RUNNING) {
            return 0;
        }
        sync();
        boolean hotbarLast = plugin.settings().hotbarLast();
        List<Player> online = participants();
        if (online.isEmpty()) {
            return 0;
        }
        checkNextSlot();
        List<Integer> done = new ArrayList<>();
        List<Component> notes = new ArrayList<>();
        for (int i = 0; i < count && shared.lockableCount() > 0; i++) {
            int slot = nextSlot >= 0 && !shared.isLocked(nextSlot) ? nextSlot : shared.pickNext(random, hotbarLast);
            ItemStack removed = shared.lock(slot);
            done.add(slot);
            if (removed != null) {
                notes.add(spill(slot, removed, online));
            }
            nextSlot = shared.pickNext(random, hotbarLast);
        }
        if (done.isEmpty()) {
            return 0;
        }
        int open = shared.openCount();
        String names = done.stream().map(Game::slotName).collect(Collectors.joining(", "));
        Bukkit.getServer().showTitle(Title.title(
                Component.text(done.size() == 1 ? "한 칸이 사라졌다!" : done.size() + "칸이 사라졌다!", NamedTextColor.RED, TextDecoration.BOLD),
                Component.text(names + " · 남은 칸 " + open + "/" + SharedSlots.SIZE, NamedTextColor.YELLOW), LOCK_TIMES));
        Bukkit.getServer().playSound(LOCK_SOUND);
        broadcast(Component.text(names + " 칸이 사라졌습니다! 남은 칸 " + open + "/" + SharedSlots.SIZE, NamedTextColor.RED));
        notes.forEach(note -> Bukkit.getServer().sendMessage(note));
        if (shared.lockableCount() == 0) {
            broadcast(Component.text("남은 건 " + slotName(SharedSlots.KEPT) + " 한 칸뿐! 엔더 드래곤을 잡으세요!", NamedTextColor.DARK_RED));
        } else if (plugin.settings().showNextSlot()) {
            broadcast(Component.text("다음에 사라질 칸: " + slotName(nextSlot) + " (" + LockTimer.words(timer.remaining()) + " 뒤)", NamedTextColor.GRAY));
        }
        plugin.saveState();
        updateBar();
        return done.size();
    }

    /** Brings back up to {@code count} of the most recently locked slots and returns how many came back. */
    int unlock(int count) {
        if (phase != Phase.RUNNING) {
            return 0;
        }
        sync();
        List<Integer> done = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int slot = shared.unlockLast();
            if (slot < 0) {
                break;
            }
            done.add(slot);
        }
        if (done.isEmpty()) {
            return 0;
        }
        checkNextSlot();
        String names = done.stream().map(Game::slotName).collect(Collectors.joining(", "));
        Bukkit.getServer().playSound(UNLOCK_SOUND);
        broadcast(Component.text(names + " 칸이 돌아왔습니다! 남은 칸 " + shared.openCount() + "/" + SharedSlots.SIZE, NamedTextColor.GREEN));
        plugin.saveState();
        updateBar();
        return done.size();
    }

    void dragonKilled(World world, Player killer) {
        if (phase != Phase.RUNNING || timer.paused() || world.getEnvironment() != World.Environment.THE_END
                || (killer != null && !plays(killer))
                || participants().stream().noneMatch(player -> player.getWorld().equals(world))) {
            return;
        }
        finisher = killer == null ? null : killer.getName();
        if (!finish(Phase.CLEARED)) {
            finisher = null;
            return;
        }
        shared.clearItems();
        updateBar();
        credits.play(roll());
    }

    void playCredits() {
        if (phase == Phase.CLEARED) {
            credits.play(roll());
        }
    }

    Credits.Roll roll() {
        return new Credits.Roll(elapsed, shared.openCount(), finisher, List.copyOf(players.values()));
    }

    void onJoin(Player player) {
        blocked.remove(player.getUniqueId());
        if (!player.isDead() && !recoverBeforeJoin(player)) {
            blocked.add(player.getUniqueId());
            return;
        }
        if (phase == Phase.RUNNING && plays(player) && !player.isDead()) {
            attach(player);
        } else {
            strip(player);
        }
        updateBar();
        if (phase == Phase.RUNNING && timer.paused() && player.hasPermission(InveCatPlugin.ADMIN)) {
            player.sendMessage(InveCatPlugin.PREFIX.append(Component.text(
                    "일시정지 상태입니다. 모두 들어오면 /invecat resume", NamedTextColor.YELLOW)));
        }
    }

    private boolean recoverBeforeJoin(Player player) {
        if (phase != Phase.RUNNING) { return originals.restore(player); }
        return plays(player) || originals.restoreOlder(player, session);
    }

    private void attach(Player player) {
        if (storage.linked(player) || blocked.contains(player.getUniqueId())) { return; }
        if (!originals.protect(player, session, plugin.settings())) {
            blocked.add(player.getUniqueId());
            return;
        }
        link(player);
    }

    private void link(Player player) {
        player.closeInventory();
        player.setItemOnCursor(null);
        storage.link(player);
        players.putIfAbsent(player.getUniqueId(), player.getName());
    }

    void onQuit(Player player) {
        if (phase == Phase.RUNNING && storage.linked(player)) {
            leave(player);
            plugin.saveState();
        }
    }

    private void leave(Player player) {
        if (storage.linked(player)) {
            // Paper saves the player's personal inventory after the quit event.
            try {
                player.closeInventory();
            } finally {
                storage.unlink(player);
            }
        }
    }

    /** Online players recover immediately. Offline/dead players keep their durable originals. */
    private boolean finish(Phase next) {
        sync();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (storage.linked(player)) { player.closeInventory(); }
        }
        phase = next;
        if (!plugin.saveState()) {
            phase = Phase.RUNNING;
            timer.pause();
            broadcast(Component.text("저장하지 못해 게임을 일시정지했습니다. 저장 공간을 확인해 주세요.", NamedTextColor.RED));
            return false;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (storage.linked(player)) { storage.unlink(player); }
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.isDead()) { originals.restore(player); }
        }
        blocked.clear();
        return true;
    }

    void onDeath(PlayerDeathEvent event) {
        Player player = event.getPlayer();
        if (phase != Phase.RUNNING || !storage.linked(player)) {
            return;
        }
        // Paper already built the normal drop list. Keep other plugins' drops and vanilla
        // curse handling. Detach before vanilla clears this player's inventory on death.
        storage.unlink(player);
        event.getDrops().removeIf(lockedItem::is);
        if (!event.getKeepInventory()) {
            for (Player other : Bukkit.getOnlinePlayers()) {
                if (!other.equals(player) && storage.linked(other) && !other.isDead()) {
                    drainMenu(other, event.getDrops());
                }
            }
            shared.clearItems();
            if (!event.getDrops().isEmpty()) {
                Location at = player.getLocation();
                broadcast(Component.text(player.getName() + "이(가) 죽어서 공유 아이템이 떨어졌습니다! ("
                        + at.getWorld().getName() + " " + at.getBlockX() + ", " + at.getBlockY() + ", " + at.getBlockZ() + ")",
                        NamedTextColor.RED));
            }
        }
        plugin.saveState();
    }

    private void drainMenu(Player player, List<ItemStack> drops) {
        ItemStack cursor = player.getItemOnCursor().clone();
        player.setItemOnCursor(null);
        addToDrops(cursor, drops);
        Inventory top = player.getOpenInventory().getTopInventory();
        if (top instanceof CraftingInventory table) {
            ItemStack[] matrix = table.getMatrix();
            for (ItemStack item : matrix) {
                addToDrops(item, drops);
            }
            table.setMatrix(new ItemStack[matrix.length]);
        } else {
            // Closing a transient menu returns the inputs to the shared inventory. It is about
            // to be erased, so collect those inputs exactly once before closing the window.
            // Never take a preview/output slot, a chest, furnace or other persistent storage.
            int inputs = MenuInputs.count(top.getType().name());
            for (int slot = 0; slot < inputs && slot < top.getSize(); slot++) {
                ItemStack item = top.getItem(slot);
                addToDrops(item, drops);
                top.setItem(slot, null);
            }
        }
        player.closeInventory();
    }

    private void addToDrops(ItemStack item, List<ItemStack> drops) {
        if (item != null && !item.isEmpty() && !lockedItem.is(item)
                && !item.containsEnchantment(Enchantment.VANISHING_CURSE)) {
            drops.add(item.clone());
        }
    }

    void onRespawn(Player player) {
        if (phase == Phase.RUNNING && plays(player)) {
            attach(player);
        } else if (!recoverBeforeJoin(player)) {
            blocked.add(player.getUniqueId());
        }
    }

    void onGameModeChange(Player player, GameMode to) {
        if (phase != Phase.RUNNING) {
            return;
        }
        boolean will = plugin.settings().gameModes().contains(to);
        if (plays(player) != will) {
            transition(player, will);
        }
    }

    void gameModesChanged(Set<GameMode> before) {
        if (phase == Phase.RUNNING) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (before.contains(player.getGameMode()) != plays(player)) {
                    transition(player, plays(player));
                }
            }
        }
    }

    private void transition(Player player, boolean entering) {
        if (!entering) {
            leave(player);
        } else if (!player.isDead()) {
            attach(player);
        }
    }

    void shutdown() {
        credits.cancel();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (phase == Phase.RUNNING) {
                leave(player);
            }
            player.hideBossBar(bar);
        }
    }

    void updateBar() {
        boolean show = phase != Phase.IDLE && plugin.settings().bossBar();
        if (show) {
            List<Player> online = participants();
            int open = shared.openCount();
            String slots = "남은 칸 " + open + "/" + SharedSlots.SIZE;
            String next = plugin.settings().showNextSlot() && nextSlot >= 0 ? " · 다음: " + slotName(nextSlot) : "";
            String clock = LockTimer.clock(timer.remaining());
            float progress = 1f;
            BossBar.Color color = BossBar.Color.WHITE;
            String text;
            if (phase == Phase.CLEARED) {
                text = "클리어! · 기록 " + LockTimer.clock(elapsed) + " · " + Credits.AUTHOR;
                color = BossBar.Color.PURPLE;
            } else if (shared.lockableCount() == 0) {
                text = "남은 건 " + slotName(SharedSlots.KEPT) + " 한 칸뿐 · 엔더 드래곤을 잡으세요!";
                color = BossBar.Color.RED;
            } else if (timer.paused()) {
                text = "일시정지 · 한 칸 사라지기까지 " + clock + next + " · " + slots;
            } else if (online.isEmpty()) {
                text = "참가자를 기다리는 중 · " + slots;
            } else {
                text = "한 칸 사라지기까지 " + clock + next + " · " + slots;
                progress = Math.clamp((float) timer.remaining() / timer.interval(), 0f, 1f);
                color = progress > 0.5f ? BossBar.Color.GREEN : progress > 0.2f ? BossBar.Color.YELLOW : BossBar.Color.RED;
            }
            bar.name(Component.text(text, NamedTextColor.WHITE));
            bar.progress(progress);
            bar.color(color);
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (show) {
                player.showBossBar(bar);
            } else {
                player.hideBossBar(bar);
            }
        }
    }

    void save(YamlConfiguration yaml) {
        sinceSave = 0;
        yaml.set("format", 2);
        yaml.set("phase", phase.name());
        if (phase == Phase.IDLE) {
            return;
        }
        yaml.set("session", session.toString());
        yaml.set("paused", timer.paused());
        yaml.set("remaining", timer.remaining());
        yaml.set("elapsed", elapsed);
        yaml.set("next-slot", nextSlot);
        yaml.set("locked", shared.lockedSlots());
        ItemStack[] items = phase == Phase.CLEARED ? new ItemStack[SharedSlots.SIZE] : snapshot();
        yaml.set("items", Base64.getEncoder().encodeToString(ItemStack.serializeItemsAsBytes(items)));
        ConfigurationSection section = yaml.createSection("players");
        players.forEach((id, name) -> section.set(id.toString(), name));
        yaml.set("finisher", finisher);
    }

    /** Restores a saved game. A running game comes back paused until everyone is back. Throws on broken data. */
    void load(YamlConfiguration yaml) {
        Phase saved = Phase.valueOf(yaml.getString("phase", "IDLE"));
        if (saved == Phase.IDLE) {
            return;
        }
        if (yaml.contains("session")) {
            session = UUID.fromString(yaml.getString("session", ""));
        }
        List<ItemStack> items = new ArrayList<>();
        for (ItemStack item : StateFiles.readItems(yaml)) {
            items.add(item == null || item.isEmpty() ? null : item);
        }
        List<Integer> locked = yaml.getIntegerList("locked").stream()
                .filter(slot -> slot >= 0 && slot < SharedSlots.SIZE && slot != SharedSlots.KEPT).distinct().toList();
        shared.restore(items, locked);
        players.clear();
        ConfigurationSection section = yaml.getConfigurationSection("players");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                players.put(UUID.fromString(key), section.getString(key, key));
            }
        }
        elapsed = Math.max(0, yaml.getLong("elapsed"));
        finisher = yaml.getString("finisher");
        nextSlot = yaml.getInt("next-slot", -1);
        phase = saved;
        checkNextSlot();
        timer.start();
        timer.setRemaining(yaml.getInt("remaining", timer.interval()));
        if (phase == Phase.RUNNING) {
            timer.pause();
        }
    }

    static String slotName(int slot) {
        if (slot < SharedSlots.HOTBAR) {
            return "핫바 " + (slot + 1) + "번";
        }
        if (slot >= SharedSlots.STORAGE) {
            return ARMOR_NAMES.get(slot - SharedSlots.STORAGE);
        }
        int index = slot - SharedSlots.HOTBAR;
        return "인벤토리 " + (index / 9 + 1) + "줄 " + (index % 9 + 1) + "번";
    }

    static void broadcast(Component message) {
        Bukkit.getServer().sendMessage(InveCatPlugin.PREFIX.append(message));
    }

    private void warn(int remaining) {
        boolean showNext = plugin.settings().showNextSlot() && nextSlot >= 0;
        if (remaining <= plugin.settings().countdownSeconds()) {
            Bukkit.getServer().showTitle(Title.title(Component.text(remaining, NamedTextColor.RED, TextDecoration.BOLD),
                    Component.text(showNext ? slotName(nextSlot) + " 칸이 곧 사라집니다" : "곧 한 칸이 사라집니다", NamedTextColor.YELLOW),
                    COUNTDOWN_TIMES));
            Bukkit.getServer().playSound(TICK_SOUND);
        } else if (remaining == WARN_AT && timer.interval() > WARN_AT) {
            broadcast(Component.text("1분 뒤 " + (showNext ? slotName(nextSlot) + " 칸이" : "한 칸이") + " 사라집니다!", NamedTextColor.YELLOW));
            Bukkit.getServer().playSound(WARN_SOUND);
        }
    }

    /** Deals with what was in a slot that just disappeared and says what happened to it. */
    private Component spill(int slot, ItemStack removed, List<Player> online) {
        String fate;
        switch (plugin.settings().lockedItem()) {
            case DELETE -> fate = "같이 사라졌습니다";
            case DROP -> {
                Player at = anyone(online);
                drop(at, removed);
                fate = at.getName() + " 발밑에 떨어졌습니다";
            }
            default -> {
                ItemStack rest = shared.insert(removed);
                if (rest == null) {
                    fate = "다른 빈 칸으로 옮겼습니다";
                } else {
                    Player at = anyone(online);
                    drop(at, rest);
                    String where = at.getName() + " 발밑에 떨어졌습니다";
                    fate = rest.getAmount() < removed.getAmount() ? "일부만 옮기고 나머지는 " + where : "빈 칸이 없어 " + where;
                }
            }
        }
        return Component.text(" " + slotName(slot) + "에 있던 ", NamedTextColor.GRAY)
                .append(removed.effectiveName().colorIfAbsent(NamedTextColor.WHITE))
                .append(Component.text(" ×" + removed.getAmount() + ": " + fate, NamedTextColor.GRAY));
    }

    private ItemStack[] snapshot() {
        ItemStack[] items = new ItemStack[SharedSlots.SIZE];
        for (int slot = 0; slot < items.length; slot++) {
            ItemStack item = shared.get(slot);
            items[slot] = lockedItem.is(item) ? null : item;
        }
        return items;
    }

    private void strip(Player player) {
        PlayerInventory inventory = player.getInventory();
        for (int slot = 0; slot < SharedSlots.SIZE; slot++) {
            if (lockedItem.is(inventory.getItem(slot))) {
                inventory.setItem(slot, null);
            }
        }
    }

    private Player anyone(List<Player> online) {
        return online.get(random.nextInt(online.size()));
    }

    private void drop(Player at, ItemStack stack) {
        int max = Math.max(1, stack.getMaxStackSize());
        for (int left = stack.getAmount(); left > 0; left -= max) {
            at.getWorld().dropItem(at.getLocation(), stack.asQuantity(Math.min(left, max)));
        }
    }
}
