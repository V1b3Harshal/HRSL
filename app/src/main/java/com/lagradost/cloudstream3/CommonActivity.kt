package com.lagradost.cloudstream3

import android.app.Activity
import android.widget.Toast
import java.lang.ref.WeakReference

object CommonActivity {
    private var currentActivityRef: WeakReference<Activity>? = null

    fun setActivity(activity: Activity?) {
        currentActivityRef = activity?.let { WeakReference(it) }
    }

    fun getActivity(): Activity? {
        return currentActivityRef?.get()
    }

    fun showToast(message: String, duration: Int? = null) {
        val act = getActivity() ?: return
        act.runOnUiThread {
            Toast.makeText(act, message, duration ?: Toast.LENGTH_SHORT).show()
        }
    }
}
