package io.verdeck.app.data

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

class AppIconCache(context: Context) {
    private val pm: PackageManager = (context.applicationContext ?: context).packageManager

    @OptIn(ExperimentalCoroutinesApi::class)
    private val iconDispatcher = Dispatchers.IO.limitedParallelism(3)
    private val scope = CoroutineScope(SupervisorJob() + iconDispatcher)

    private val cache = object : LruCache<String, ImageBitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            runCatching { value.asAndroidBitmap().allocationByteCount }
                .getOrElse { value.width * value.height * 4 }
                .coerceAtLeast(1)
    }

    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val inFlightLock = Any()
    private val inFlight = HashMap<String, InFlightLoad>()
    private val generation = AtomicLong(0)

    var cacheVersion by mutableLongStateOf(0L)
        private set

    private class InFlightLoad(
        val deferred: Deferred<ImageBitmap?>,
        var waiters: Int = 0,
    )

    fun peek(packageName: String): ImageBitmap? = cache.get(packageName)

    suspend fun load(packageName: String, sizePx: Int): ImageBitmap? {
        val clampedPx = sizePx.coerceIn(48, 256)
        repeat(2) {
            peek(packageName)?.let { return it }
            if (packageName in missing) return null

            val loadGeneration = generation.get()
            val entry = synchronized(inFlightLock) {
                peek(packageName)?.let { return it }
                if (packageName in missing) return null

                val existing = inFlight[packageName]
                if (existing != null && !existing.deferred.isCompleted && !existing.deferred.isCancelled) {
                    existing.waiters += 1
                    existing
                } else {
                    lateinit var created: InFlightLoad
                    val deferred = scope.async(start = CoroutineStart.LAZY) {
                        try {
                            val drawable = runCatching { pm.getApplicationIcon(packageName) }.getOrNull()
                            if (drawable == null) {
                                if (generation.get() == loadGeneration) {
                                    missing.add(packageName)
                                }
                                return@async null
                            }

                            currentCoroutineContext().ensureActive()
                            val bitmap = try {
                                rasterize(drawable, clampedPx)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                if (generation.get() == loadGeneration) {
                                    missing.add(packageName)
                                }
                                return@async null
                            }
                            currentCoroutineContext().ensureActive()

                            val imageBitmap = bitmap.asImageBitmap()
                            if (generation.get() == loadGeneration) {
                                cache.put(packageName, imageBitmap)
                            }
                            imageBitmap
                        } finally {
                            synchronized(inFlightLock) {
                                if (inFlight[packageName] === created) {
                                    inFlight.remove(packageName)
                                }
                            }
                        }
                    }
                    created = InFlightLoad(deferred = deferred, waiters = 1)
                    inFlight[packageName] = created
                    created
                }
            }

            entry.deferred.start()
            try {
                return entry.deferred.await()
            } catch (_: CancellationException) {
                // Propagate caller cancellation; only retry if invalidate() cancelled the shared deferred.
                currentCoroutineContext().ensureActive()
            } finally {
                synchronized(inFlightLock) {
                    entry.waiters -= 1
                    if (entry.waiters <= 0) {
                        if (inFlight[packageName] === entry) {
                            inFlight.remove(packageName)
                        }
                        entry.deferred.cancel()
                    }
                }
            }
        }
        return null
    }

    fun invalidate(packageName: String? = null) {
        if (packageName == null) {
            val next = generation.incrementAndGet()
            cache.evictAll()
            missing.clear()
            synchronized(inFlightLock) {
                inFlight.values.forEach { it.deferred.cancel() }
                inFlight.clear()
            }
            cacheVersion = next
        } else {
            cache.remove(packageName)
            missing.remove(packageName)
            synchronized(inFlightLock) {
                inFlight.remove(packageName)?.deferred?.cancel()
            }
            cacheVersion = generation.incrementAndGet()
        }
    }

    private fun rasterize(drawable: Drawable, targetPx: Int): Bitmap {
        if (drawable is BitmapDrawable) {
            val bmp = drawable.bitmap
            if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                if (bmp.width <= targetPx && bmp.height <= targetPx) {
                    return bmp
                }
                val source = if (bmp.config == Bitmap.Config.HARDWARE) {
                    bmp.copy(Bitmap.Config.ARGB_8888, false) ?: bmp
                } else {
                    bmp
                }
                if (source.config != Bitmap.Config.HARDWARE) {
                    val scale = minOf(
                        targetPx.toFloat() / source.width,
                        targetPx.toFloat() / source.height,
                    )
                    val dstW = (source.width * scale).roundToInt().coerceAtLeast(1)
                    val dstH = (source.height * scale).roundToInt().coerceAtLeast(1)
                    val scaled = Bitmap.createScaledBitmap(source, dstW, dstH, true)
                    if (source !== bmp && scaled !== source) {
                        source.recycle()
                    }
                    return scaled
                }
            }
        }
        val bitmap = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    private companion object {
        const val MAX_CACHE_BYTES = 20 * 1024 * 1024
    }
}
