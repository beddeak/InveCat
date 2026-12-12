package io.github.beddeak.invecat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * The one inventory every participant shares, indexed like {@code PlayerInventory#setItem(int, ItemStack)}:
 * 0-8 hotbar, 9-35 the rows above it, 36-39 armor, 40 off hand. Every slot except {@link #KEPT} can be locked.
 */
final class SharedSlots<T> {

    static final int HOTBAR = 9;
    static final int STORAGE = 36;
    static final int SIZE = 41;
    /** Hotbar slot 1 never disappears, so there is always one slot left. */
    static final int KEPT = 0;
    static final int LOCKABLE = SIZE - 1;

    interface Stacks<T> {
        /** Same item and data, ignoring the amount. */
        boolean similar(T a, T b);

        int amount(T stack);

        int max(T stack);

        T withAmount(T stack, int amount);
    }

    interface Storage<T> {
        T get(int slot);
        void set(int slot, T value);
    }

    private final Storage<T> items;
    private final T marker;
    private final Stacks<T> stacks;
    private final boolean[] locked = new boolean[SIZE];
    private final List<Integer> lockOrder = new ArrayList<>();

    SharedSlots(Stacks<T> stacks, Storage<T> items, T marker) {
        this.items = items;
        this.marker = marker;
        this.stacks = stacks;
    }

    T get(int slot) {
        return locked[slot] ? null : items.get(slot);
    }

    void set(int slot, T stack) {
        items.set(slot, locked[slot] ? marker : stack);
    }

    boolean isLocked(int slot) {
        return locked[slot];
    }

    List<Integer> lockedSlots() {
        return List.copyOf(lockOrder);
    }

    int openCount() {
        return SIZE - lockOrder.size();
    }

    /** How many slots can still be locked. */
    int lockableCount() {
        return LOCKABLE - lockOrder.size();
    }

    /** Empties every slot and unlocks them all. */
    void reset() {
        Arrays.fill(locked, false);
        clearItems();
        lockOrder.clear();
    }

    /** Empties every slot that is not locked. */
    void clearItems() {
        for (int slot = 0; slot < SIZE; slot++) {
            set(slot, null);
        }
    }

    /** Locks {@code slot} and returns what was in it. */
    T lock(int slot) {
        if (slot < 0 || slot >= SIZE || slot == KEPT || locked[slot]) {
            return null;
        }
        T removed = items.get(slot);
        items.set(slot, marker);
        locked[slot] = true;
        lockOrder.add(slot);
        return removed;
    }

    /** Unlocks the most recently locked slot and returns it, or -1 when nothing is locked. */
    int unlockLast() {
        if (lockOrder.isEmpty()) {
            return -1;
        }
        int slot = lockOrder.removeLast();
        locked[slot] = false;
        items.set(slot, null);
        return slot;
    }

    /** Picks a random lockable open slot, or -1 when none is left. {@code hotbarLast} saves the hotbar for the end. */
    int pickNext(Random random, boolean hotbarLast) {
        List<Integer> open = new ArrayList<>();
        for (int slot = hotbarLast ? HOTBAR : 0; slot < SIZE; slot++) {
            if (slot != KEPT && !locked[slot]) {
                open.add(slot);
            }
        }
        if (open.isEmpty() && hotbarLast) {
            for (int slot = 0; slot < HOTBAR; slot++) {
                if (slot != KEPT && !locked[slot]) {
                    open.add(slot);
                }
            }
        }
        return open.isEmpty() ? -1 : open.get(random.nextInt(open.size()));
    }

    /** Keep a preview only if it still obeys the configured order after unlock or reload. */
    boolean validNext(int slot, boolean hotbarLast) {
        if (slot <= KEPT || slot >= SIZE || locked[slot]) {
            return false;
        }
        if (hotbarLast && slot < HOTBAR) {
            for (int i = HOTBAR; i < SIZE; i++) {
                if (!locked[i]) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Stacks {@code stack} into open storage slots and returns what did not fit, or null. */
    T insert(T stack) {
        int left = stacks.amount(stack);
        for (int slot = 0; slot < STORAGE && left > 0; slot++) {
            T there = items.get(slot);
            if (locked[slot] || there == null || !stacks.similar(there, stack)) {
                continue;
            }
            int moved = Math.min(stacks.max(there) - stacks.amount(there), left);
            if (moved > 0) {
                items.set(slot, stacks.withAmount(there, stacks.amount(there) + moved));
                left -= moved;
            }
        }
        for (int slot = 0; slot < STORAGE && left > 0; slot++) {
            if (locked[slot] || items.get(slot) != null) {
                continue;
            }
            int moved = Math.min(stacks.max(stack), left);
            items.set(slot, stacks.withAmount(stack, moved));
            left -= moved;
        }
        return left <= 0 ? null : stacks.withAmount(stack, left);
    }

    /** Restores saved state. {@code saved} may be shorter than {@link #SIZE}; null entries are empty. */
    void restore(List<T> saved, List<Integer> lockedSlots) {
        reset();
        for (int slot = 0; slot < Math.min(saved.size(), SIZE); slot++) {
            items.set(slot, saved.get(slot));
        }
        for (int slot : lockedSlots) {
            lock(slot);
        }
    }
}
