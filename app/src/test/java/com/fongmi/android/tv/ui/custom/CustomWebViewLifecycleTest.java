package com.fongmi.android.tv.ui.custom;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class CustomWebViewLifecycleTest {

    @Test
    public void teardownDestroysChildrenAndRunsExactReleaseSequenceOnce() {
        CustomWebView.LifecycleGuard guard = new CustomWebView.LifecycleGuard();
        List<String> events = new ArrayList<>();

        assertTrue(guard.canAddChild());
        assertTrue(guard.addChild(() -> events.add("child1:stop")));
        assertTrue(guard.addChild(() -> events.add("child2:stop")));
        assertFalse(guard.canAddChild());
        assertFalse(guard.addChild(() -> events.add("child3:shouldNotRun")));

        assertTrue(guard.markStopping());
        assertFalse(guard.markStopping());
        assertTrue(guard.isStopped());
        assertFalse(guard.canAddChild());

        AtomicInteger superDestroyCalls = new AtomicInteger();
        CustomWebView.WebViewOps ops = new CustomWebView.WebViewOps() {
            @Override
            public void removeCallbacks() {
                events.add("removeCallbacks");
            }

            @Override
            public void hideDialog() {
                events.add("hideDialog");
            }

            @Override
            public void detachFromParent() {
                events.add("detachFromParent");
            }

            @Override
            public void clearClient() {
                events.add("clearClient");
            }

            @Override
            public void stopLoading() {
                events.add("stopLoading");
            }

            @Override
            public void loadBlank(String blankUrl) {
                events.add("loadBlank:" + blankUrl);
            }

            @Override
            public void clearHistory() {
                events.add("clearHistory");
            }

            @Override
            public void removeAllViews() {
                events.add("removeAllViews");
            }

            @Override
            public void pauseWebView() {
                events.add("pauseWebView");
            }

            @Override
            public void destroyWebView() {
                guard.markDestroy(() -> {
                    superDestroyCalls.incrementAndGet();
                    events.add("destroy");
                });
            }
        };

        guard.teardown(ops);
        // Repeated teardown & destroy must be strict no-ops
        guard.teardown(ops);
        guard.markDestroy(() -> {
            superDestroyCalls.incrementAndGet();
            events.add("destroy:duplicate");
        });

        assertTrue(guard.isDestroyed());
        assertEquals(1, superDestroyCalls.get());
        assertEquals(Arrays.asList(
                "child1:stop",
                "child2:stop",
                "removeCallbacks",
                "hideDialog",
                "detachFromParent",
                "clearClient",
                "stopLoading",
                "loadBlank:about:blank",
                "clearHistory",
                "removeAllViews",
                "pauseWebView",
                "destroy"
        ), events);
    }
}
