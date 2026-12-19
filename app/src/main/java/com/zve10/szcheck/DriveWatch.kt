package com.zve10.szcheck

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.io.Closeable

internal interface Notices : Closeable { val notice: Notice }

internal enum class Mount { MOUNTED, EJECTING, UNMOUNTED, ABSENT, UNKNOWN }
internal enum class Notice { NONE, EJECT, COMPLETE, REMOVED, INVALID }
/** Only accept an ordered pair for the original removable volume. Invalidate on any other event. */
internal fun advance(previous: Notice, next: Notice, same: Boolean): Notice = when {
    !same || previous == Notice.INVALID -> Notice.INVALID
    previous == Notice.NONE && next == Notice.EJECT -> Notice.EJECT
    previous == Notice.EJECT && next == Notice.COMPLETE -> Notice.COMPLETE
    previous == Notice.COMPLETE && next == Notice.REMOVED -> Notice.REMOVED
    else -> Notice.INVALID
}

private fun extraVolumes(context: Context): List<StorageVolume>? = try {
    val all = context.getSystemService(StorageManager::class.java)?.storageVolumes
    if (all == null || all.count { it.isPrimary && !it.isRemovable } != 1) null
    else all.filter { !it.isPrimary || it.isRemovable }
} catch (_: Exception) { null }

internal fun volumes(app: Context): List<LocalVolume> =
    extraVolumes(app)?.map { LocalVolume(it.uuid, it.isRemovable, it.state, it.isEmulated, it.isPrimary) }
        ?: throw LinkError("系统存储卷无法确认")

private fun StorageVolume.isCandidate() = !isPrimary && isRemovable && !isEmulated && !uuid.isNullOrBlank()
private fun StorageVolume.mount() = when (state) {
    Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY -> Mount.MOUNTED
    Environment.MEDIA_UNMOUNTED -> Mount.UNMOUNTED
    Environment.MEDIA_EJECTING -> Mount.EJECTING
    else -> Mount.UNKNOWN
}

// Never persist a volume ID, path, or label. Ignore stale sticky broadcasts.
internal class DriveWatch private constructor(private val app: Context, private val key: String) : Notices {
    @Volatile override var notice = Notice.NONE
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (isInitialStickyBroadcast) return
            try {
                val vol = IntentCompat.getParcelableExtra(intent, StorageVolume.EXTRA_STORAGE_VOLUME, StorageVolume::class.java)
                val next = when {
                    intent.action == Intent.ACTION_MEDIA_EJECT &&
                        (vol?.mount() == Mount.EJECTING || vol?.mount() == Mount.MOUNTED) -> Notice.EJECT
                    intent.action == Intent.ACTION_MEDIA_UNMOUNTED && vol?.mount() == Mount.UNMOUNTED -> Notice.COMPLETE
                    // After a verified unmount the storage driver may leave the USB interface.
                    // Only a matching, clean removal can be considered after the app owns it.
                    intent.action == Intent.ACTION_MEDIA_REMOVED && vol?.state == Environment.MEDIA_REMOVED -> Notice.REMOVED
                    else -> Notice.INVALID
                }
                notice = advance(notice, next, vol != null && vol.isCandidate() && vol.uuid.equals(key, true))
            } catch (_: Exception) { notice = Notice.INVALID }
        }
    }

    private fun register() {
        val filter = IntentFilter().apply {
            addDataScheme("file")
            listOf(Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_MOUNTED,
                Intent.ACTION_MEDIA_CHECKING, Intent.ACTION_MEDIA_SHARED, Intent.ACTION_MEDIA_REMOVED,
                Intent.ACTION_MEDIA_BAD_REMOVAL, Intent.ACTION_MEDIA_UNMOUNTABLE, Intent.ACTION_MEDIA_NOFS)
                .forEach { addAction(it) }
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun close() { app.unregisterReceiver(receiver) }

    companion object {
        fun start(app: Context, target: Target): DriveWatch =
            DriveWatch(app,target.uuid).also { it.register() }
    }
}
