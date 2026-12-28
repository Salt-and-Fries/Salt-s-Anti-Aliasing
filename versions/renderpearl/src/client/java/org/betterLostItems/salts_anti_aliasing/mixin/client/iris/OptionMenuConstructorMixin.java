package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import net.irisshaders.iris.gui.element.widget.AbstractElementWidget;
import net.irisshaders.iris.gui.element.widget.OptionMenuConstructor;
import net.irisshaders.iris.shaderpack.option.menu.OptionMenuElement;
import net.irisshaders.iris.shaderpack.option.menu.OptionMenuOptionElement;
import org.betterLostItems.salts_anti_aliasing.client.compat.iris.IrisAaOptionValues;
import org.betterLostItems.salts_anti_aliasing.client.compat.iris.LockedAaOptionWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = OptionMenuConstructor.class, remap = false)
abstract class OptionMenuConstructorMixin {
    @Inject(method = "createWidget", at = @At("HEAD"), cancellable = true)
    private static void saltsAntiAliasing$lockAaWidget(OptionMenuElement element,
            CallbackInfoReturnable<AbstractElementWidget<?>> callback) {
        if (element instanceof OptionMenuOptionElement option
                && option.getAppliedOptionValues() instanceof IrisAaOptionValues values
                && values.isLocked(option.optionId)) {
            callback.setReturnValue(new LockedAaOptionWidget(option));
        }
    }
}
