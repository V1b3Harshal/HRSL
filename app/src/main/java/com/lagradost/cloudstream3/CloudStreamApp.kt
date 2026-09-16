package com.lagradost.cloudstream3

import android.app.Application
import android.content.Context
import java.lang.ref.WeakReference

open class CloudStreamApp : Application() {
    companion object {
        private var _context: WeakReference<Context>? = null
        var context: Context?
            get() = _context?.get()
            set(value) {
                _context = if (value != null) WeakReference(value) else null
            }
    }
}
