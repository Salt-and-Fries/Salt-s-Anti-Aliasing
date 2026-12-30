package org.betterLostItems.salts_anti_aliasing.client.compat;

/** Only enable pipeline mixins for known combinations of game and Iris internals. */
final class IrisCompatibility {
    private IrisCompatibility() {}

    static boolean supports(String game, String iris) {
        return switch (game) {
            case "26.3" -> iris.equals("1.12.3") || iris.startsWith("1.12.3+");
            case "26.4" -> iris.equals("1.12.4+mc26.4") || iris.equals("1.12.5+mc26.4.1");
            case "26.4.1" -> iris.equals("1.12.5+mc26.4.1");
            default -> false;
        };
    }
}
