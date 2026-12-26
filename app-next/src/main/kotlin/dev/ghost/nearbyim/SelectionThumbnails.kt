package dev.ghost.nearbyim

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.*

/** Activity-scoped subscriptions. Only local, bounded thumbnails enter Coil's memory cache. */
internal class SelectionThumbnails(private val context: Context, private val side: Int = 144) : AutoCloseable {
    private data class Source(val uri: Uri)
    private class Pending {
        val subscribers = mutableSetOf<(Bitmap?) -> Unit>()
        lateinit var job: Job
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pending = mutableMapOf<Uri, Pending>()
    private val failed = linkedSetOf<Uri>()
    private val loader = ImageLoader.Builder(context)
        .diskCache(null)
        .diskCachePolicy(CachePolicy.DISABLED)
        .memoryCache { MemoryCache.Builder().maxSizeBytes(4L * 1024 * 1024).weakReferencesEnabled(false).build() }
        .fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(2))
        .components {
            add(Fetcher.Factory<Source> { data, _, _ ->
                Fetcher {
                    val bitmap = runInterruptible { PhotoDecoder.decode(context.contentResolver, data.uri, side) }
                    ImageFetchResult(bitmap.asImage(), isSampled = false, dataSource = DataSource.DISK)
                }
            })
        }
        .build()

    fun bind(uri: Uri, receive: (Bitmap?) -> Unit): AutoCloseable {
        if (!scope.isActive || uri in failed) return AutoCloseable {}
        val request = pending.getOrPut(uri) {
            Pending().also { entry ->
                entry.job = scope.launch(start = CoroutineStart.LAZY) {
                    val image = try {
                        val input = ImageRequest.Builder(context).data(Source(uri))
                            .size(side).memoryCacheKey("$side:$uri").build()
                        val result = loader.execute(input) as? SuccessResult
                        (result?.image as? BitmapImage)?.bitmap
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
                    if (pending[uri] !== entry) return@launch
                    pending.remove(uri)
                    if (image == null) {
                        failed.add(uri)
                        if (failed.size > 256) failed.remove(failed.first())
                    }
                    entry.subscribers.toList().forEach { it(image) }
                    entry.subscribers.clear()
                }
            }
        }
        request.subscribers.add(receive)
        request.job.start()
        return AutoCloseable {
            request.subscribers.remove(receive)
            if (request.subscribers.isEmpty() && pending.remove(uri, request)) request.job.cancel()
        }
    }

    override fun close() {
        scope.cancel()
        pending.clear()
        failed.clear()
        loader.shutdown()
    }
}
