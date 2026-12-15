package com.fongmi.android.tv.player.parse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class ParseJobBoundsTest {

    @Test
    public void boundedExecutorCapsConcurrencyAndAllowsCoreTimeout() throws Exception {
        ThreadPoolExecutor pool = ParseJob.newBoundedExecutor();
        try {
            assertEquals(ParseJob.MAX_PARSE_THREADS, pool.getCorePoolSize());
            assertEquals(ParseJob.MAX_PARSE_THREADS, pool.getMaximumPoolSize());
            assertTrue(pool.getMaximumPoolSize() <= 3);
            assertTrue(pool.allowsCoreThreadTimeOut());
            assertEquals(ParseJob.KEEP_ALIVE_SECONDS, pool.getKeepAliveTime(TimeUnit.SECONDS));

            int tasks = 15;
            CountDownLatch done = new CountDownLatch(tasks);
            AtomicInteger active = new AtomicInteger();
            AtomicInteger peak = new AtomicInteger();
            AtomicInteger daemonThreads = new AtomicInteger();

            for (int i = 0; i < tasks; i++) {
                pool.execute(() -> {
                    int now = active.incrementAndGet();
                    peak.accumulateAndGet(now, Math::max);
                    if (Thread.currentThread().isDaemon() && Thread.currentThread().getName().startsWith("ParseJob-worker-")) {
                        daemonThreads.incrementAndGet();
                    }
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        active.decrementAndGet();
                        done.countDown();
                    }
                });
            }

            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertTrue("Peak concurrency exceeded bound: " + peak.get(), peak.get() <= ParseJob.MAX_PARSE_THREADS);
            assertEquals(tasks, daemonThreads.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void webViewCreationRespectsDoneFlagAndConcurrencyLimit() {
        assertTrue(ParseJob.canCreateWebView(false, 0));
        assertTrue(ParseJob.canCreateWebView(false, 1));
        assertFalse(ParseJob.canCreateWebView(false, ParseJob.MAX_WEB_VIEWS));
        assertFalse(ParseJob.canCreateWebView(false, ParseJob.MAX_WEB_VIEWS + 1));
        assertFalse(ParseJob.canCreateWebView(true, 0));
    }
}
