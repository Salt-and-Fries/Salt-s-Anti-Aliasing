package org.betterLostItems.salts_anti_aliasing.client.compat.iris;

import java.util.List;
import java.util.Set;
import org.betterLostItems.salts_anti_aliasing.client.compat.LoadedMods;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public final class IrisMixinPlugin implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return true;
    }

    @Override
    public List<String> getMixins() {
        return LoadedMods.irisAaSupported()
                ? List.of("IrisMixin", "IrisRenderTargetsMixin", "OptionMenuConstructorMixin", "ProfileSetMixin", "ShaderPackOptionsMixin",
                        "IrisMsaaFrontendCommandEncoderMixin", "IrisMsaaGraphicsPipelineMixin", "IrisMsaaGraphicsShaderMixin",
                        "IrisMsaaRenderPassCacheMixin", "IrisMsaaRenderingPipelineMixin", "IrisMsaaVulkanCommandEncoderMixin",
                        "IrisMsaaWorldCommandsMixin")
                : List.of();
    }

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> targets, Set<String> otherTargets) {}
    @Override public void preApply(String name, ClassNode node, String mixin, IMixinInfo info) {}
    @Override public void postApply(String name, ClassNode node, String mixin, IMixinInfo info) {}
}
