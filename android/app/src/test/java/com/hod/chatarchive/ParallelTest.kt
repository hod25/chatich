package com.hod.chatarchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ParallelTest {
    @Test fun everyItemRunsOnceAndNoMoreThanTheLimitAtATime() {
        val seen = ConcurrentLinkedQueue<Int>()
        val now = AtomicInteger()
        val most = AtomicInteger()
        val together = CountDownLatch(3)
        inParallel((1..200).toList(), 3, { false }) { item, _ ->
            most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
            together.countDown()
            assertTrue(together.await(5, TimeUnit.SECONDS))
            seen += item
            now.decrementAndGet()
        }
        assertEquals((1..200).toList(), seen.sorted())
        assertEquals(3, most.get())
    }

    @Test fun oneWorkerKeepsTheOrder() {
        val seen = ConcurrentLinkedQueue<Int>()
        inParallel((1..50).toList(), 1, { false }) { item, _ -> seen += item }
        assertEquals((1..50).toList(), seen.toList())
    }

    @Test fun nothingToDo() = inParallel(emptyList<Int>(), 3, { true }) { _, _ -> error("no items") }

    @Test fun theFirstFailureStopsTheOthersAndIsTheOneThrown() {
        val othersRunning = CountDownLatch(2)
        val ended = AtomicInteger()
        val started = AtomicInteger()
        val e = assertThrows(IOException::class.java) {
            inParallel((1..100).toList(), 3, { false }) { item, stop ->
                started.incrementAndGet()
                if (item == 1) {
                    assertTrue(othersRunning.await(5, TimeUnit.SECONDS))
                    throw IOException("disk full")
                }
                othersRunning.countDown()
                while (!stop()) Thread.sleep(1)
                Thread.sleep(50)
                ended.incrementAndGet()
                throw Cancelled()
            }
        }
        assertEquals("disk full", e.message)
        assertEquals(3, started.get())
        assertEquals("returned before the other uploads ended", 2, ended.get())
    }

    @Test fun cancellingStopsBeforeTheNextItem() {
        val cancelled = AtomicBoolean()
        val finishedAll = AtomicBoolean()
        assertThrows(Cancelled::class.java) {
            inParallel((1..100).toList(), 3, cancelled::get) { item, _ ->
                cancelled.set(true)
                if (item == 100) finishedAll.set(true)
            }
        }
        assertFalse(finishedAll.get())
    }
}
