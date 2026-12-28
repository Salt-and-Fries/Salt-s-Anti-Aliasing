package org.betterLostItems.salts_anti_aliasing.validation;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.input.KeyEvent;

final class TestInput {
    private TestInput() {}

    static KeyEvent tab() {
        return new KeyEvent(InputConstants.KEY_TAB, 9, 0, false);
    }
}
