package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.NativeDrainException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FsrRecoveryTest {
    @Test void missingTransformSkipsDispatchButDoesNotLatchTheProvider() {
        List<String> calls = new ArrayList<>();
        for (boolean valid : new boolean[]{false, true}) {
            FsrResolution.finish(valid, () -> calls.add("render"), () -> calls.add("discard"),
                    () -> calls.add("scene"), failure -> fail("provider disabled for a missing transform"));
        }
        assertEquals(List.of("discard", "scene", "render"), calls);
    }

    @Test void captureDispatchAndEncodeFailuresRestoreTheSceneExactlyOnceBeforeDisabling() {
        for (String stage : List.of("capture", "dispatch", "encode")) {
            List<String> calls = new ArrayList<>();
            FsrResolution.finish(true, () -> {
                if (stage.equals("capture")) throw new IllegalStateException(stage);
                FsrResolution.checkResult(stage.equals("dispatch") ? -3 : 0);
                throw new IllegalStateException(stage);
            }, () -> calls.add("discard"), () -> calls.add("scene"), failure -> calls.add(failure.getMessage()));
            String reason = stage.equals("dispatch") ? "AMD FSR evaluate returned -3" : stage;
            assertEquals(List.of("discard", "scene", reason), calls);
        }
    }

    @Test void failureToRestorePreservesBothErrorsAndAbortsTheFrame() {
        var dispatch = new IllegalStateException("dispatch");
        var restore = new IllegalStateException("restore");
        assertSame(restore, assertThrows(IllegalStateException.class,
                () -> FsrResolution.finish(true, () -> { throw dispatch; }, () -> {},
                        () -> { throw restore; }, failure -> fail("cannot continue"))));
        assertArrayEquals(new Throwable[]{dispatch}, restore.getSuppressed());
    }

    @Test void failedPresenterDrainCannotRetryOrRecordFallbackCommands() {
        var lost = new NativeDrainException("presenter");
        assertSame(lost, assertThrows(NativeDrainException.class,
                () -> FsrResolution.finish(true, () -> { throw lost; }, () -> fail("discard"),
                        () -> fail("fallback"), failure -> fail("retry"))));
    }
}
