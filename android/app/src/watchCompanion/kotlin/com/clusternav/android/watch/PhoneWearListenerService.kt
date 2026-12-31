package com.clusternav.android.watch

import android.os.Handler
import android.os.Looper
import com.clusternav.android.ClusterNavApplication
import com.clusternav.core.watch.WatchCodec
import com.clusternav.core.watch.WatchMessage
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

class PhoneWearListenerService : WearableListenerService() {
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path != WearDataLayerWatchLink.PATH_OKAY) return
        val decoded = WatchCodec.decode(messageEvent.data) as? WatchMessage.Okay ?: return
        val app = application as? ClusterNavApplication ?: return
        mainHandler.post {
            app.container.watchLink.deliverOkay(decoded.value)
        }
    }
}
