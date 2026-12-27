package com.hod.chatarchive

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Runs [work] on every item, on up to [workers] threads, and returns when all of them have ended.
 * The first failure stops the others, through the function that [work] receives, and is thrown here.
 */
internal fun <T> inParallel(items: List<T>, workers: Int, cancelled: () -> Boolean, work: (T, () -> Boolean) -> Unit) {
    val next = AtomicInteger()
    val failure = AtomicReference<Throwable>()
    val stop = { failure.get() != null || cancelled() }
    val threads = List(minOf(workers, items.size)) {
        thread(name = "upload-$it") {
            try {
                while (true) {
                    val item = items.getOrNull(next.getAndIncrement()) ?: break
                    if (stop()) throw Cancelled()
                    work(item, stop)
                }
            } catch (e: Throwable) {
                failure.compareAndSet(null, e)
            }
        }
    }
    threads.forEach { it.join() }
    failure.get()?.let { throw it }
}
