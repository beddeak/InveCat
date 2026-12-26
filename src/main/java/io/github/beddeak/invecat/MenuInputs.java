package io.github.beddeak.invecat;

/** Input slots returned to the player on close, starting at slot zero. */
final class MenuInputs {
    private MenuInputs() { }

    static int count(String type) {
        return switch (type) {
            case "BEACON", "STONECUTTER" -> 1;
            case "ANVIL", "GRINDSTONE", "CARTOGRAPHY", "MERCHANT", "ENCHANTING" -> 2;
            case "SMITHING", "SMITHING_NEW", "LOOM" -> 3;
            default -> 0;
        };
    }
}
