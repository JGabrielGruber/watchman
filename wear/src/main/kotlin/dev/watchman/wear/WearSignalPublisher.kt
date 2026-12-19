package dev.watchman.wear

import android.util.Log
import dev.watchman.core.SignalPublisher
import dev.watchman.core.SignalSample
import dev.watchman.protocol.SignalWireCodec
import dev.watchman.protocol.WatchmanPaths

/**
 * Local encoding publisher stub used until `play-services-wearable` is added to the Gradle build.
 * Replace with a Wearable Data Layer implementation sending to:
 * - MessageClient path: WatchmanPaths.SIGNAL_MESSAGE
 * - DataClient path: WatchmanPaths.BATTERY_STATE_DATA
 */
class LoggingSignalPublisher : SignalPublisher {
    override suspend fun publish(sample: SignalSample): Result<Unit> = runCatching {
        val bytes = SignalWireCodec.encode(sample)
        Log.i(
            TAG,
            "Encoded ${bytes.size} bytes for ${WatchmanPaths.SIGNAL_MESSAGE} (id=${sample.id}, type=${sample.type})",
        )
    }

    private companion object {
        const val TAG = "WatchmanWear"
    }
}
