package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.lwjgl.vulkan.VkAttachmentReference2;
import org.lwjgl.vulkan.VkSubpassDescription2;

/** RenderPearl 26.4 treats LOAD and CLEAR as prior uses when constructing OIT preserve lists.
 * Vulkan applies them on first use. Until then no earlier subpass has contents to preserve
 * (VUID-VkRenderPassCreateInfo2-None-10916). Retain all subsequent preservation requests. */
public final class SubpassPreservation {
    private SubpassPreservation() {}

    public static void removePrematureReferences(VkSubpassDescription2.Buffer passes) {
        if (passes.remaining() <= 1) return;
        long used = 0; // RenderPearl layouts represent up to 64 attachments with a long.
        for (int i = passes.position(); i < passes.limit(); i++) {
            var pass = passes.get(i);
            var preserve = pass.pPreserveAttachments();
            if (preserve != null) {
                int kept = 0;
                for (int p = 0; p < preserve.limit(); p++) {
                    int index = preserve.get(p);
                    if ((used & (1L << index)) != 0) preserve.put(kept++, index);
                }
                pass.pPreserveAttachments(kept == 0 ? null : preserve.limit(kept));
            }
            used |= references(pass.pInputAttachments()) | references(pass.pColorAttachments())
                    | references(pass.pResolveAttachments());
            var depth = pass.pDepthStencilAttachment();
            if (depth != null && depth.attachment() >= 0) used |= 1L << depth.attachment();
        }
    }

    private static long references(VkAttachmentReference2.Buffer references) {
        if (references == null) return 0;
        long bits = 0;
        for (int i = references.position(); i < references.limit(); i++) {
            int index = references.get(i).attachment();
            if (index >= 0) bits |= 1L << index;
        }
        return bits;
    }
}
