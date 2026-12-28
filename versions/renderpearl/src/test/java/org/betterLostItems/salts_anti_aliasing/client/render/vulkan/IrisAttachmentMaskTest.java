package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class IrisAttachmentMaskTest {
    @Test void nonContiguousFormatMasksAreOrderIndependent() {
        assertEquals(2, IrisMsaaPasses.commonSamples(8, 1|2|8, 1|2|4, 1|2|4|8));
        assertEquals(2, IrisMsaaPasses.commonSamples(8, 1|2|4, 1|2|8, 1|2|4|8));
        assertEquals(1, IrisMsaaPasses.commonSamples(8, 1|8, 1|2|4));
        assertEquals(1, IrisMsaaPasses.commonSamples(8, 1|2|4, 1));
    }
}
