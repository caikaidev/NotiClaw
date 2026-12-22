package dev.ian.noticlaw.ai.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NativeStreamAwaiterTest {

    @Test
    fun returnsAfterNativeDone() = runTest {
        var finish: ((Throwable?) -> Unit)? = null
        val result = async {
            NativeStreamAwaiter.await(
                start = { finish = it },
                cancelNative = { fail("must not cancel") },
                onNativeStillRunning = { fail("must not abandon") }
            )
            "done"
        }
        runCurrent()
        assertFalse(result.isCompleted)
        finish!!(null)
        assertEquals("done", result.await())
    }

    @Test
    fun rethrowsNativeError() = runTest {
        val error = IllegalStateException("rendered string does not start with previous")
        try {
            NativeStreamAwaiter.await(
                start = { it(error) },
                cancelNative = {},
                onNativeStillRunning = {}
            )
            fail("expected error")
        } catch (thrown: IllegalStateException) {
            assertEquals(error.message, thrown.message)
        }
    }

    @Test
    fun timeoutWaitsForNativeStopBeforeHandingBackTheHandle() = runTest {
        val events = mutableListOf<String>()
        var finish: ((Throwable?) -> Unit)? = null
        try {
            withTimeout(3_500L) {
                NativeStreamAwaiter.await(
                    start = { finish = it },
                    cancelNative = {
                        events += "cancel_requested"
                        // The native worker acknowledges the cancel a little later.
                        this@runTest.launch {
                            delay(200L)
                            events += "native_stopped"
                            finish!!(IllegalStateException("cancelled"))
                        }
                    },
                    onNativeStillRunning = { events += "abandoned" }
                )
            }
            fail("expected timeout")
        } catch (expected: CancellationException) {
            events += "caller_resumed"
        }
        assertEquals(listOf("cancel_requested", "native_stopped", "caller_resumed"), events)
    }

    @Test
    fun nativeThatIgnoresCancelIsReportedInsteadOfFreed() = runTest {
        var abandoned: Job? = null
        var finish: ((Throwable?) -> Unit)? = null
        val caller = launch {
            NativeStreamAwaiter.await(
                start = { finish = it },
                cancelNative = {},
                cancelGraceMillis = 1_000L,
                onNativeStillRunning = { abandoned = it }
            )
        }
        runCurrent()
        caller.cancel()
        advanceTimeBy(999L)
        runCurrent()
        assertNull("Still inside the grace period", abandoned)
        advanceTimeBy(2L)
        runCurrent()
        assertTrue(caller.isCancelled)
        val pending = assertNotNullJob(abandoned)
        assertFalse(pending.isCompleted)
        finish!!(null)
        runCurrent()
        assertTrue("Owner learns when native work finally stops", pending.isCompleted)
    }

    private fun assertNotNullJob(job: Job?): Job {
        assertNotNull(job)
        return job!!
    }
}
