package io.github.beddeak.invecat;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.EnumMap;
import java.util.List;

/**
 * Paper 26.3 storage and equipment shared by reference. Normal server inventory actions
 * therefore act on one set of stacks in main-thread order, including drops, crafts and
 * swaps. Selection, cursor, personal ender chests, health and hunger are independent.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
final class LinkedInventory implements SharedSlots.Storage<ItemStack> {

    private static final int STORAGE = SharedSlots.STORAGE;
    /** Bukkit inventory slots 36-40, in order. */
    private static final String[] EQUIPMENT_SLOTS = {"FEET", "LEGS", "CHEST", "HEAD", "OFFHAND"};

    private final Field inventoryItems;
    private final Field inventoryEquipment;
    private final Field equipmentItems;
    private final Method withSize;
    private final Object empty;
    private final Class<? extends Enum> slotType;
    private final Enum[] equipmentSlots = new Enum[EQUIPMENT_SLOTS.length];
    private final Method asNms;
    private final Method asBukkit;
    private final Method isEmpty;

    private final List<Object> items;
    private final EnumMap equipment;

    private LinkedInventory() throws ReflectiveOperationException {
        ClassLoader loader = Bukkit.getServer().getClass().getClassLoader();
        Class<?> inventory = Class.forName("net.minecraft.world.entity.player.Inventory", false, loader);
        Class<?> entityEquipment = Class.forName("net.minecraft.world.entity.EntityEquipment", false, loader);
        Class<?> nonNullList = Class.forName("net.minecraft.core.NonNullList", false, loader);
        Class<?> itemStack = Class.forName("net.minecraft.world.item.ItemStack", false, loader);
        Class<?> craftItemStack = Class.forName(Bukkit.getServer().getClass().getPackageName() + ".inventory.CraftItemStack", true, loader);
        slotType = (Class<? extends Enum>) Class.forName("net.minecraft.world.entity.EquipmentSlot", true, loader);
        inventoryItems = writable(inventory.getDeclaredField("items"));
        inventoryEquipment = writable(inventory.getDeclaredField("equipment"));
        equipmentItems = writable(entityEquipment.getDeclaredField("items"));
        withSize = nonNullList.getMethod("withSize", int.class, Object.class);
        empty = itemStack.getField("EMPTY").get(null);
        isEmpty = itemStack.getMethod("isEmpty");
        asNms = craftItemStack.getMethod("asNMSCopy", ItemStack.class);
        Method toBukkit = null;
        for (Method method : craftItemStack.getMethods()) {
            if (method.getName().equals("asBukkitCopy") && method.getParameterCount() == 1 && method.getParameterTypes()[0].isAssignableFrom(itemStack)) {
                toBukkit = method;
            }
        }
        if (toBukkit == null) {
            throw new NoSuchMethodException("CraftItemStack.asBukkitCopy");
        }
        asBukkit = toBukkit;
        for (int i = 0; i < EQUIPMENT_SLOTS.length; i++) {
            equipmentSlots[i] = Enum.valueOf(slotType, EQUIPMENT_SLOTS[i]);
        }
        items = newList(STORAGE);
        equipment = new EnumMap(slotType);
    }

    static LinkedInventory create() {
        try {
            return new LinkedInventory();
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("공유 인벤토리 초기화 실패. Paper 26.3 빌드 246을 확인하세요.", e);
        }
    }

    /** Points {@code player}'s inventory at the shared storage. What they held before is dropped from memory. */
    void link(Player player) {
        try {
            Object inventory = handle(player.getInventory());
            if (inventoryItems.get(inventory) != items) {
                inventoryItems.set(inventory, items);
            }
            Object playerEquipment = inventoryEquipment.get(inventory);
            if (equipmentItems.get(playerEquipment) != equipment) {
                equipmentItems.set(playerEquipment, equipment);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Gives {@code player} an empty inventory of their own again, if they were sharing. */
    void unlink(Player player) {
        try {
            Object inventory = handle(player.getInventory());
            if (inventoryItems.get(inventory) == items) {
                inventoryItems.set(inventory, newList(STORAGE));
            }
            Object playerEquipment = inventoryEquipment.get(inventory);
            if (equipmentItems.get(playerEquipment) == equipment) {
                equipmentItems.set(playerEquipment, new EnumMap(slotType));
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    boolean linked(Player player) {
        try {
            return inventoryItems.get(handle(player.getInventory())) == items;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public ItemStack get(int slot) {
        return bukkit(slot < STORAGE ? items.get(slot) : equipment.get(equipmentSlots[slot - STORAGE]));
    }

    @Override
    public void set(int slot, ItemStack item) {
        Object stack = nms(item);
        if (slot < STORAGE) {
            items.set(slot, stack);
        } else {
            equipment.put(equipmentSlots[slot - STORAGE], stack);
        }
    }

    private ItemStack bukkit(Object item) {
        try {
            if (item == null || (boolean) isEmpty.invoke(item)) {
                return null;
            }
            return (ItemStack) asBukkit.invoke(null, item);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private Object nms(ItemStack item) {
        try {
            return item == null || item.isEmpty() ? empty : asNms.invoke(null, item);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Object> newList(int size) {
        try {
            return (List<Object>) withSize.invoke(null, size, empty);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The server object behind a Bukkit inventory ({@code CraftInventory#getInventory}). */
    private static Object handle(Inventory inventory) throws ReflectiveOperationException {
        return inventory.getClass().getMethod("getInventory").invoke(inventory);
    }

    private static Field writable(Field field) {
        field.setAccessible(true);
        return field;
    }
}
