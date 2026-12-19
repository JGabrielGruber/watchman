package dev.watchman.mobile.wearable

import android.util.Log
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import dev.watchman.mobile.AppContainer
import dev.watchman.protocol.WatchmanPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WatchmanWearableListenerService : WearableListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path != WatchmanPaths.SIGNAL_MESSAGE) return
        val bytes = messageEvent.data
        serviceScope.launch {
            val result = AppContainer.get(applicationContext).ingestionPipeline.ingestEncoded(bytes)
            result.onFailure { err ->
                Log.w(TAG, "Failed to ingest message from ${messageEvent.sourceNodeId}", err)
            }
        }
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        val payloads = mutableListOf<ByteArray>()
        for (event in dataEvents) {
            if (event.type != DataEvent.TYPE_CHANGED) continue
            if (event.dataItem.uri.path != WatchmanPaths.BATTERY_STATE_DATA) continue
            val map = DataMapItem.fromDataItem(event.dataItem).dataMap
            map.getByteArray(KEY_PAYLOAD)?.let { payloads += it }
        }
        if (payloads.isEmpty()) return

        serviceScope.launch {
            val pipeline = AppContainer.get(applicationContext).ingestionPipeline
            for (bytes in payloads) {
                pipeline.ingestEncoded(bytes).onFailure { err ->
                    Log.w(TAG, "Failed to ingest battery DataItem", err)
                }
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "WatchmanMobile"
        const val KEY_PAYLOAD = "payload"
    }
}
