package com.clusternav.android.watch

import android.content.Context

object WatchLinkFactory {
    fun create(context: Context): WatchLink = WearDataLayerWatchLink(context)
}
