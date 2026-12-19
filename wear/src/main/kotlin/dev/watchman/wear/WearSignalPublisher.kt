package dev.watchman.wear

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dev.watchman.core.SignalPublisher
import dev.watchman.core.SignalSample
import dev.watchman.core.SignalType
import dev.watchman.protocol.SignalWireCodec
import dev.watchman.protocol.WatchmanPaths
import kotlinx.coroutines.tasks.await

/**
 * Publishes encoded [SignalSample] payloads to paired phone nodes via the Wearable Data Layer:
 * - MessageClient for low-latency push ([WatchmanPaths.SIGNAL_MESSAGE])
 * - DataClient for durable latest battery state reconciliation ([WatchmanPaths.BATTERY_STATE_DATA])
 */
class WearableDataLayerPublisher(
    context: Context,
) : SignalPublisher {
    private val appContext = context.applicationContext
    private val nodeClient by lazy { Wearable.getNodeClient(appContext) }
    private val messageClient by lazy { Wearable.getMessageClient(appContext) }
    private val dataClient by lazy { Wearable.getDataClient(appContext) }

    override suspend fun publish(sample: SignalSample): Result<Unit> = runCatching {
        val bytes = SignalWireCodec.encode(sample)

        // Persist latest battery snapshot for reconnect sync even if no node is currently reachable.
        if (sample.type == SignalType.BATTERY) {
            val request = PutDataMapRequest.create(WatchmanPaths.BATTERY_STATE_DATA).apply {
                dataMap.putByteArray(KEY_PAYLOAD, bytes)
                dataMap.putLong(KEY_OBSERVED_AT, sample.observedAt.toEpochMilli())
            }.asPutDataRequest().setUrgent()
            dataClient.putDataItem(request).await()
        }

        val nodes = nodeClient.connectedNodes.await()
        if (nodes.isEmpty()) {
            Log.w(TAG, "No connected phone node; battery snapshot queued in DataClient")
            return@runCatching
        }

        for (node in nodes) {
            messageClient.sendMessage(node.id, WatchmanPaths.SIGNAL_MESSAGE, bytes).await()
        }
        Log.i(TAG, "Sent ${bytes.size} bytes to ${nodes.size} node(s) on ${WatchmanPaths.SIGNAL_MESSAGE}")
    }

    companion object {
        private const val TAG = "WatchmanWear"
        const val KEY_PAYLOAD = "payload"
        const val KEY_OBSERVED_AT = "observedAtEpochMs"
    }
}
