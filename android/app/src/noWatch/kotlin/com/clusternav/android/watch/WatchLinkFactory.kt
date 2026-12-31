package com.clusternav.android.watch

import android.content.Context

object WatchLinkFactory {
    fun create(@Suppress("UNUSED_PARAMETER") context: Context): WatchLink = NoOpWatchLink()
}
