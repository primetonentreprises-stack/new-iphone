package app.prosensor.camera

import android.media.ImageReader

/**
 * An ImageReader that closes only when nobody needs it.
 *
 * Closing a reader destroys images that are still being written to disk or are on their way from
 * the sensor. Switching lens or leaving the app right after pressing the shutter would then lose
 * the photo, so each expected image is counted, and the reader closes once all are dealt with.
 */
internal class HeldReader(val reader: ImageReader) {
    private var outstanding = 0
    private var closing = false
    private var closed = false

    @Synchronized fun expect() { outstanding++ }

    @Synchronized fun done() {
        if (outstanding > 0) outstanding--
        if (closing && outstanding == 0) close()
    }

    @Synchronized fun closeWhenIdle() {
        closing = true
        if (outstanding == 0) close()
    }

    @Synchronized fun isIdle() = outstanding == 0

    /** For when the camera is gone and the remaining images will never arrive. */
    @Synchronized fun close() {
        if (!closed) { closed = true; reader.close() }
    }
}
