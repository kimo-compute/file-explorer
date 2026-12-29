package com.offline.filemanager.ui.components

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.os.Build
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import uniffi.rust_core.FileCategory
import uniffi.rust_core.FileEntry
import java.io.File
import kotlin.coroutines.resume

/**
 * File identity used for the in-memory thumbnail cache. Including the
 * modification time and size ensures an edited file is decoded again without
 * needing any persistent cache invalidation.
 */
data class ThumbnailKey(
    val path: String,
    val modified: Long,
    val size: Long,
)

/**
 * Bounded, in-memory thumbnail loader.
 *
 * - Images are decoded with [ThumbnailUtils] on a 2-slot IO dispatcher.
 * - APK launcher icons are extracted with [PackageManager] on a separate
 *   1-slot IO dispatcher so slow package parsing cannot starve images.
 * - Results live in a small [LruCache] (3 MB) keyed by path/mtime/size.
 * - Nothing is written to disk and the cache is cleared when the folder
 *   changes, when the owner is disposed, and under memory pressure.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ThumbnailLoader(context: Context) : ComponentCallbacks2 {
    private enum class Kind { IMAGE, APK }

    private class Request(val deferred: Deferred<Bitmap?>) {
        var refs: Int = 1
    }

    private val appContext = context.applicationContext

    private val cache = object : LruCache<ThumbnailKey, Bitmap>(CACHE_MAX_BYTES) {
        override fun sizeOf(key: ThumbnailKey, value: Bitmap): Int =
            value.byteCount.coerceAtLeast(1)
    }

    // Bounded LRU set of keys that failed to decode so scrolling past a
    // corrupted file does not retry it on every pass.
    private val failed = object : LinkedHashMap<ThumbnailKey, Unit>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<ThumbnailKey, Unit>?,
        ): Boolean = size > MAX_FAILED_KEYS
    }

    private val lock = Any()
    private val inFlight = HashMap<ThumbnailKey, Request>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val imageDispatcher = Dispatchers.IO.limitedParallelism(IMAGE_PARALLELISM)
    private val apkDispatcher = Dispatchers.IO.limitedParallelism(APK_PARALLELISM)

    private var closed = false
    private var currentFolder: String? = null

    init {
        appContext.registerComponentCallbacks(this)
    }

    fun keyOf(entry: FileEntry): ThumbnailKey =
        ThumbnailKey(entry.path, entry.modified, entry.size.toLong())

    fun supports(entry: FileEntry): Boolean = kindOf(entry) != null

    fun peek(key: ThumbnailKey): Bitmap? = cache.get(key)

    fun isFailed(key: ThumbnailKey): Boolean = synchronized(lock) {
        failed.containsKey(key)
    }

    /**
     * Load a thumbnail, reusing an in-flight decode for the same key if one
     * already exists. Cancelling the calling coroutine cancels the shared
     * decode once no other caller is waiting for it.
     */
    suspend fun load(entry: FileEntry, key: ThumbnailKey, targetSizePx: Int): Bitmap? {
        peek(key)?.let { return it }
        val kind = kindOf(entry) ?: return null

        val request = synchronized(lock) {
            if (closed || failed.containsKey(key)) return null
            cache.get(key)?.let { return it }
            val existing = inFlight[key]
            if (existing != null) {
                existing.refs++
                existing
            } else {
                val deferred = scope.async(dispatcherFor(kind)) {
                    decode(entry, key, kind, targetSizePx)
                }
                Request(deferred).also { inFlight[key] = it }
            }
        }

        return try {
            request.deferred.await()
        } finally {
            release(key, request)
        }
    }

    /** Clear cached thumbnails and cancel work belonging to the previous folder. */
    fun onFolderChanged(path: String) {
        val changed = synchronized(lock) {
            if (currentFolder == path) {
                false
            } else {
                currentFolder = path
                true
            }
        }
        if (changed) clear()
    }

    /** Evict decoded bitmaps without cancelling work for visible rows. */
    fun clearCache() {
        cache.evictAll()
    }

    /** Cancel outstanding requests and drop every cached bitmap. */
    fun clear() {
        val requests = synchronized(lock) {
            val pending = inFlight.values.map { it.deferred }
            inFlight.clear()
            failed.clear()
            pending
        }
        requests.forEach { deferred ->
            if (!deferred.isCompleted) deferred.cancel()
        }
        cache.evictAll()
    }

    /** Release everything; the loader cannot be used after this call. */
    fun close() {
        val requests = synchronized(lock) {
            if (closed) return
            closed = true
            val pending = inFlight.values.map { it.deferred }
            inFlight.clear()
            failed.clear()
            pending
        }
        runCatching { appContext.unregisterComponentCallbacks(this) }
        requests.forEach { deferred ->
            if (!deferred.isCompleted) deferred.cancel()
        }
        scope.cancel()
        cache.evictAll()
    }

    private fun release(key: ThumbnailKey, request: Request) {
        val cancel = synchronized(lock) {
            request.refs--
            if (request.refs <= 0) {
                if (inFlight[key] === request) inFlight.remove(key)
                !request.deferred.isCompleted
            } else {
                false
            }
        }
        if (cancel) request.deferred.cancel()
    }

    private fun dispatcherFor(kind: Kind) = when (kind) {
        Kind.IMAGE -> imageDispatcher
        Kind.APK -> apkDispatcher
    }

    private fun kindOf(entry: FileEntry): Kind? = when {
        entry.isDir -> null
        entry.category == FileCategory.IMAGE -> Kind.IMAGE
        entry.category == FileCategory.ANDROID_PACKAGE ||
            entry.name.endsWith(".apk", ignoreCase = true) -> Kind.APK
        else -> null
    }

    private suspend fun decode(
        entry: FileEntry,
        key: ThumbnailKey,
        kind: Kind,
        targetSizePx: Int,
    ): Bitmap? {
        val result = try {
            when (kind) {
                Kind.IMAGE -> decodeImage(entry, targetSizePx)
                Kind.APK -> decodeApk(entry, targetSizePx)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        // If the request was cancelled while decoding, do not cache a failure.
        currentCoroutineContext().ensureActive()

        // Discard results for files that were modified or removed mid-decode.
        val validResult = result?.takeIf { isStillCurrent(entry) }
        if (validResult != null) {
            synchronized(lock) {
                if (!closed) cache.put(key, validResult)
            }
        } else {
            synchronized(lock) {
                if (!closed) failed[key] = Unit
            }
        }
        return validResult
    }

    private fun isStillCurrent(entry: FileEntry): Boolean {
        val file = File(entry.path)
        if (!file.isFile) return false
        if (entry.size > 0uL && file.length().toULong() != entry.size) return false
        if (entry.modified > 0L && file.lastModified() / 1000L != entry.modified) return false
        return true
    }

    private suspend fun decodeImage(entry: FileEntry, targetSizePx: Int): Bitmap? =
        suspendCancellableCoroutine { continuation ->
            val file = File(entry.path)
            if (!file.isFile || !file.canRead()) {
                continuation.resume(null)
                return@suspendCancellableCoroutine
            }

            val signal = CancellationSignal()
            continuation.invokeOnCancellation {
                runCatching { signal.cancel() }
            }

            val bitmap = try {
                ThumbnailUtils.createImageThumbnail(
                    file,
                    Size(targetSizePx, targetSizePx),
                    signal,
                )
            } catch (_: Throwable) {
                null
            }

            if (continuation.isActive) {
                continuation.resume(bitmap)
            }
        }

    private fun decodeApk(entry: FileEntry, targetSizePx: Int): Bitmap? {
        val file = File(entry.path)
        if (!file.isFile || !file.canRead()) return null

        val packageManager = appContext.packageManager
        val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageArchiveInfo(
                file.path,
                PackageManager.PackageInfoFlags.of(0L),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageArchiveInfo(file.path, 0)
        } ?: return null

        val appInfo = packageInfo.applicationInfo ?: return null
        if (appInfo.icon == 0) return null

        // PackageManager needs both source paths to resolve the archive's
        // resources without installing the APK.
        appInfo.sourceDir = file.path
        appInfo.publicSourceDir = file.path

        val drawable = try {
            appInfo.loadIcon(packageManager)
        } catch (_: Throwable) {
            null
        } ?: return null

        return try {
            drawable.toBitmap(targetSizePx, targetSizePx, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            cache.evictAll()
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        cache.evictAll()
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    private companion object {
        const val CACHE_MAX_BYTES = 3 * 1024 * 1024
        const val MAX_FAILED_KEYS = 128
        const val IMAGE_PARALLELISM = 2
        const val APK_PARALLELISM = 1
    }
}
