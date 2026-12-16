package app.noctra.feature.reader

import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hardware-key page turning. The activity forwards volume keys here while a
 * reader is open (and the setting is on); the reader collects [turns].
 */
object ReaderKeys {
    private val open = AtomicInteger(0)
    private val _turns = MutableSharedFlow<Boolean>(extraBufferCapacity = 8)

    /** `true` to go forward, `false` to go back. */
    val turns: SharedFlow<Boolean> = _turns.asSharedFlow()

    val readerOpen: Boolean get() = open.get() > 0

    fun onReaderShown() {
        open.incrementAndGet()
    }

    fun onReaderHidden() {
        open.decrementAndGet()
    }

    /** Handles a volume key; returns true if it was consumed. */
    fun handle(event: KeyEvent, inverted: Boolean): Boolean {
        val down = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> true
            KeyEvent.KEYCODE_VOLUME_UP -> false
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) _turns.tryEmit(down != inverted)
        return true
    }
}
