package app.pwhs.blockads.ui.browser.download

import android.content.Context
import android.content.ContextWrapper

/** Implemented by the activity so downloads can ask for storage access on Android 9 and older. */
interface StoragePermissionHost {
    fun withStoragePermission(onGranted: () -> Unit)
}

fun Context.findStoragePermissionHost(): StoragePermissionHost? {
    var current: Context? = this
    while (current != null) {
        if (current is StoragePermissionHost) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}
