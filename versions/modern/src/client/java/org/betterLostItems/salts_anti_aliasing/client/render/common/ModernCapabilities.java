package org.betterLostItems.salts_anti_aliasing.client.render.common;

import java.util.EnumMap;
import java.util.Set;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.render.api.RenderCapability;

/** Mode requirements are constant. The active device and providers are queried at frame setup. */
final class ModernCapabilities {
    private static final EnumMap<AntiAliasingMode, Set<RenderCapability>> REQUIRED = new EnumMap<>(AntiAliasingMode.class);
    static {
        for (var mode : AntiAliasingMode.values()) REQUIRED.put(mode, requirements(mode));
    }

    private ModernCapabilities() {}

    static Set<RenderCapability> requiredCapabilities(AntiAliasingMode mode) {
        return REQUIRED.get(mode);
    }

    private static Set<RenderCapability> requirements(AntiAliasingMode mode) {
        return switch (mode) {
            case OFF, NIS_SHARPEN -> Set.of();
            case FXAA, SMAA, SMAA_NIS_SHARPEN -> Set.of(RenderCapability.POST_PROCESSING);
            case MSAA -> Set.of(RenderCapability.MULTISAMPLE_AA);
            case SSAA -> Set.of(RenderCapability.INTERNAL_RESOLUTION);
            case SGSR1_UPSCALE, NIS_UPSCALE, FSR1_UPSCALE, FSR1_RCAS -> Set.of(
                    RenderCapability.INTERNAL_RESOLUTION,
                    RenderCapability.SPATIAL_UPSCALING
            );
            case SGSR2_SUPER_RESOLUTION -> Set.of(RenderCapability.INTERNAL_RESOLUTION,
                    RenderCapability.SPATIAL_UPSCALING,RenderCapability.TEMPORAL_AA);
            case XESS_SUPER_RESOLUTION -> Set.of(RenderCapability.INTERNAL_RESOLUTION,
                    RenderCapability.SPATIAL_UPSCALING, RenderCapability.TEMPORAL_AA, RenderCapability.XESS_UPSCALING);
            case DLSS_SUPER_RESOLUTION -> Set.of(
                    RenderCapability.INTERNAL_RESOLUTION,
                    RenderCapability.SPATIAL_UPSCALING,
                    RenderCapability.TEMPORAL_AA,
                    RenderCapability.VENDOR_UPSCALING
            );
            case FSR2_SUPER_RESOLUTION, FSR3_SUPER_RESOLUTION -> Set.of(
                    RenderCapability.INTERNAL_RESOLUTION,
                    RenderCapability.SPATIAL_UPSCALING,
                    RenderCapability.TEMPORAL_AA,
                    RenderCapability.FSR_UPSCALING
            );
            case FSR3_SUPER_RESOLUTION_FRAME_GENERATION -> Set.of(
                    RenderCapability.INTERNAL_RESOLUTION,
                    RenderCapability.SPATIAL_UPSCALING,
                    RenderCapability.TEMPORAL_AA,
                    RenderCapability.FSR_UPSCALING,
                    RenderCapability.FSR_FRAME_GENERATION
            );
            case TAA -> Set.of(RenderCapability.POST_PROCESSING, RenderCapability.TEMPORAL_AA);
        };
    }
}
