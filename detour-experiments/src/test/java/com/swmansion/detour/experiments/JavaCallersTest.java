package com.swmansion.detour.experiments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

// In Java, to prove that a Java app can call what Kotlin offers as suspend functions.
@RunWith(RobolectricTestRunner.class)
public class JavaCallersTest {

    @Test
    public void theSuspendFunctionsHaveCallbackOverloads() throws InterruptedException {
        AtomicInteger done = new AtomicInteger();
        AtomicReference<DetourRemoteConfigRefreshResult> refreshed = new AtomicReference<>();
        // Not called: before start() it would wait for the rest of the process.
        Consumer<Runnable> waitUntilReady = DetourExperiments::waitUntilReady;

        DetourExperiments.flush(done::incrementAndGet);
        DetourExperiments.clearData(done::incrementAndGet);
        DetourExperiments.refreshRemoteConfig(refreshed::set);
        long deadline = System.currentTimeMillis() + 5_000;
        while ((done.get() < 2 || refreshed.get() == null) && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(10);
        }

        assertNotNull(waitUntilReady);
        assertEquals(2, done.get());
        assertFalse(refreshed.get().getChanged());
        assertNull(refreshed.get().getConfig());
    }
}
