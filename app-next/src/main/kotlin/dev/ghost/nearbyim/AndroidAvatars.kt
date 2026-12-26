package dev.ghost.nearbyim

import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import dev.ghost.nearbyim.core.AvatarStore
import dev.ghost.nearbyim.core.Identicon
import java.util.concurrent.*

/** The controller supplies authenticated identity roots. Cache and observers live on the main thread. */
class AndroidAvatars private constructor(private val context: Context) {
    fun interface Listener { fun changed(root: String) }
    data class Entry(val model: Identicon.Model, val bitmap: Bitmap?)
    private val main = Handler(Looper.getMainLooper())
    private val io = ThreadPoolExecutor(1,1,0L,TimeUnit.SECONDS,ArrayBlockingQueue(128))
    private val cache = LinkedHashMap<String,Entry>(16,.75f,true)
    private val observers = mutableMapOf<String,MutableSet<(Entry)->Unit>>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val pending = mutableMapOf<String,Any>()
    private var bytes = 0

    companion object {
        private var instance: AndroidAvatars? = null
        @Synchronized @JvmStatic fun get(context: Context): AndroidAvatars =
            instance ?: AndroidAvatars(context.applicationContext).also { instance=it }
    }

    fun listen(listener: Listener) { listeners.addIfAbsent(listener) }
    fun unlisten(listener: Listener) { listeners.remove(listener) }
    fun observe(root: String, update: (Entry)->Unit): AutoCloseable {
        val group = observers.getOrPut(root) { mutableSetOf() }
        group.add(update)
        cache[root]?.let(update) ?: request(root)
        return AutoCloseable {
            group.remove(update)
            if (group.isEmpty()) observers.remove(root)
        }
    }
    fun committed(root: String) {
        refresh(root)
        main.post { listeners.forEach { it.changed(root) } }
    }
    fun refresh(root: String?) {
        if (root == null) return
        main.post {
            remove(root)
            pending.remove(root)
            request(root)
        }
    }
    private fun remove(root: String) {
        // Compose may still draw the previous frame. Leave bitmap retirement to GC.
        val old = cache.remove(root) ?: return
        bytes -= old.bitmap?.allocationByteCount ?: 0
    }
    private fun request(root: String) {
        if (pending.containsKey(root)) return
        val token = Any()
        pending[root] = token
        try {
            io.execute {
                var model = Identicon.neutral()
                val bitmap = try {
                    model = Identicon.fromPublicKey(root)
                    val data = AvatarStore(context.filesDir.canonicalFile.toPath().resolve("avatars"),root).snapshot().png()
                    if (data.isEmpty()) null else AvatarImages.preview(data)
                } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
                main.post {
                    if (pending[root] !== token) return@post
                    pending.remove(root)
                    val entry = Entry(model,bitmap)
                    cache[root] = entry
                    bytes += bitmap?.allocationByteCount ?: 0
                    observers[root]?.forEach { it(entry) }
                    while (cache.size>128 || bytes>2*1024*1024) remove(cache.keys.first())
                }
            }
        } catch (_: RejectedExecutionException) { pending.remove(root) }
    }
    fun notificationAvatar(root: String?): Bitmap? {
        if (root == null) return null
        val entry = cache[root] ?: run { request(root); return null }
        val result = Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val dark = AppAppearance.isDark(context)
        val rect = RectF(0f,0f,96f,96f)
        val radius = if (entry.bitmap == null) 12f else 48f
        canvas.clipPath(Path().apply { addRoundRect(rect,radius,radius,Path.Direction.CW) })
        canvas.drawColor(entry.model.background(dark))
        if (entry.bitmap != null) canvas.drawBitmap(entry.bitmap,null,rect,paint)
        else {
            val unit = 96f/9
            paint.color = entry.model.foreground(dark)
            for (y in 0..6) for (x in 0..6) if (entry.model.filled(x,y))
                canvas.drawRect((x+1)*unit,(y+1)*unit,(x+2)*unit,(y+2)*unit,paint)
        }
        return result
    }
}
