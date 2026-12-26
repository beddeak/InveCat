package io.github.beddeak.invecat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MenuInputsTest {
    @Test void collectsOnlyInputsNeverResultSlots() {
        for (String menu : new String[]{"STONECUTTER", "BEACON"}) assertEquals(1, MenuInputs.count(menu));
        for (String menu : new String[]{"ANVIL", "GRINDSTONE", "MERCHANT", "CARTOGRAPHY", "ENCHANTING"}) {
            assertEquals(2, MenuInputs.count(menu));
        }
        for (String menu : new String[]{"SMITHING", "SMITHING_NEW", "LOOM"}) assertEquals(3, MenuInputs.count(menu));
    }

    @Test void neverTakesFromPersistentContainersOrUnknownMenus() {
        for (String menu : new String[]{"CHEST", "ENDER_CHEST", "BARREL", "FURNACE", "SHULKER_BOX", "HOPPER", "CUSTOM"}) {
            assertEquals(0, MenuInputs.count(menu));
        }
    }
}
