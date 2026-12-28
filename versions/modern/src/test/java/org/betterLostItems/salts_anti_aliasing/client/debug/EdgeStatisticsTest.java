package org.betterLostItems.salts_anti_aliasing.client.debug;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EdgeStatisticsTest {
    @Test void primeDimensionsAndBlankImages() {
        assertEquals(4, EdgeStatistics.stride(1919, 1079));
        var flat = EdgeStatistics.analyze((x, y) -> 0, 64, 64, AntiAliasingMode.OFF);
        assertEquals(0, flat.edgeCoverage());
        assertEquals(0, flat.qualityScore());
        var step = EdgeStatistics.analyze((x, y) -> x < 32 ? 0 : -1, 64, 64, AntiAliasingMode.OFF);
        assertTrue(step.edgeCoverage() > 0);
    }
}
