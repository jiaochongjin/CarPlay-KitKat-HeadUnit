package com.andrerinas.openheadunit.connection.carplaynative

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CarPlayTouchCoalescerTest {

    private class FakeScheduler : CarPlayTouchCoalescer.Scheduler {
        val posted = ArrayList<Pair<Runnable, Long>>()
        val removed = ArrayList<Runnable>()
        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            posted.add(runnable to delayMs)
        }

        override fun remove(runnable: Runnable) {
            removed.add(runnable)
        }

        /** Runs the oldest posted runnable, as the handler would when its delay elapses. */
        fun fireOldest() {
            posted.removeAt(0).first.run()
        }
    }

    private fun pts(x: Float, down: Boolean = true) = listOf(CarPlayNativeTouch.Point(0, x, 10f, down))

    @Test
    fun `moves are coalesced to the latest position once per interval`() {
        val scheduler = FakeScheduler()
        val sent = ArrayList<List<CarPlayNativeTouch.Point>>()
        val coalescer = CarPlayTouchCoalescer(24L, scheduler, send = { sent.add(it) })

        coalescer.submit(pts(1f), urgent = false)
        coalescer.submit(pts(2f), urgent = false)
        coalescer.submit(pts(3f), urgent = false)

        assertEquals(0, sent.size)
        assertEquals(1, scheduler.posted.size)
        assertEquals(24L, scheduler.posted[0].second)
        scheduler.fireOldest()
        assertEquals(1, sent.size)
        assertEquals(3f, sent[0][0].x)

        coalescer.submit(pts(4f), urgent = false)
        assertEquals(2, scheduler.posted.size)
        scheduler.fireOldest()
        assertEquals(2, sent.size)
        assertEquals(4f, sent[1][0].x)
    }

    @Test
    fun `down and up are sent immediately and drop a pending move`() {
        val scheduler = FakeScheduler()
        val sent = ArrayList<List<CarPlayNativeTouch.Point>>()
        val coalescer = CarPlayTouchCoalescer(24L, scheduler, send = { sent.add(it) })

        coalescer.submit(pts(0f, down = true), urgent = true)
        assertEquals(1, sent.size)
        coalescer.submit(pts(5f, down = true), urgent = false)
        coalescer.submit(pts(7f, down = false), urgent = true)

        assertEquals(2, sent.size)
        assertFalse(sent[1][0].down)
        assertEquals(7f, sent[1][0].x)
        assertEquals(1, scheduler.removed.size)

        // The stale scheduled flush finds nothing pending and sends nothing.
        scheduler.fireOldest()
        assertEquals(2, sent.size)
    }

    @Test
    fun `reset drops a pending move and cancels the scheduled flush`() {
        val scheduler = FakeScheduler()
        val sent = ArrayList<List<CarPlayNativeTouch.Point>>()
        val coalescer = CarPlayTouchCoalescer(24L, scheduler, send = { sent.add(it) })

        coalescer.submit(pts(1f), urgent = false)
        coalescer.reset()
        assertEquals(1, scheduler.removed.size)
        scheduler.fireOldest()
        assertEquals(0, sent.size)
    }
}
