package com.running.tracker.friends

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow

/** running://friend and running://request links opened from outside, waiting for the UI. */
object DeepLinks {
    val pending = MutableStateFlow<Uri?>(null)
}
