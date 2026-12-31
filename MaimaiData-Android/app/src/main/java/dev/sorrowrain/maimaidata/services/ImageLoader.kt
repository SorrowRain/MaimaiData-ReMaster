package dev.sorrowrain.maimaidata.services

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import coil3.Image as CoilImage
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Size
import coil3.toBitmap
import dev.sorrowrain.maimaidata.R
import dev.sorrowrain.maimaidata.models.SongData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Singleton Coil 3 [ImageLoader] manager with memory + disk caching in `context.cacheDir/song_covers`,
 * multi-CDN fallback composable [CoverImageView], and offscreen bitmap loader [loadCoverBitmap].
 */
object CoverImageManager {
    private const val DISK_CACHE_DIR = "song_covers"
    private const val MAX_DISK_CACHE_BYTES = 256L * 1024L * 1024L
    private const val AMBIENT_SIZE = 24
    private const val DEADLINE_HEADER = "X-Internal-Image-Deadline"
    private val ambientMemory = LruCache<Pair<String, String>, Bitmap>(256)

    @Volatile
    private var singletonLoader: ImageLoader? = null

    private val coverHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", MaimaiAPI.APP_USER_AGENT)
                    .build()
                chain.proceed(req)
            }
            .build()
    }

    fun imageLoader(context: Context): ImageLoader {
        singletonLoader?.let { return it }
        return synchronized(this) {
            singletonLoader ?: buildImageLoader(context.applicationContext).also {
                singletonLoader = it
            }
        }
    }

    private fun buildImageLoader(appContext: Context): ImageLoader {
        val cacheDir = File(appContext.cacheDir, DISK_CACHE_DIR)
        return ImageLoader.Builder(appContext)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = {
                    Call.Factory { request ->
                        val deadline = request.header(DEADLINE_HEADER)?.toLongOrNull()
                        val cleanRequest = if (deadline == null) request else request.newBuilder().removeHeader(DEADLINE_HEADER).build()
                        coverHttpClient.newCall(cleanRequest).also { call ->
                            if (deadline != null) {
                                call.timeout().timeout((deadline - System.nanoTime()).coerceAtLeast(1L), TimeUnit.NANOSECONDS)
                            }
                        }
                    }
                }))
            }
            .memoryCachePolicy(CachePolicy.ENABLED)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(appContext, 0.22)
                    .build()
            }
            .diskCachePolicy(CachePolicy.ENABLED)
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.toOkioPath())
                    .maxSizeBytes(MAX_DISK_CACHE_BYTES)
                    .build()
            }
            .crossfade(true)
            .build()
    }

    fun cacheSizeBytes(context: Context): Long {
        val loaderSize = singletonLoader?.diskCache?.size
        if (loaderSize != null && loaderSize > 0L) {
            return loaderSize
        }
        val dir = File(context.applicationContext.cacheDir, DISK_CACHE_DIR)
        return computeDirectorySize(dir)
    }

    fun clearCache(context: Context) {
        ambientMemory.evictAll()
        val appContext = context.applicationContext
        val oldLoader = synchronized(this) {
            singletonLoader.also { singletonLoader = null }
        }
        oldLoader?.memoryCache?.clear()
        oldLoader?.diskCache?.clear()
        oldLoader?.shutdown()
        val dir = File(appContext.cacheDir, DISK_CACHE_DIR)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    /** Memory-only miniature of the displayed jacket, keyed by song and source identity. */
    fun ambientCover(song: SongData, image: CoilImage): Bitmap? {
        val key = song.id to song.coverCacheKey
        return synchronized(ambientMemory) {
            ambientMemory[key]?.let { return@synchronized it }
            val original = image.toBitmap()
            if (original.config == Bitmap.Config.HARDWARE) return@synchronized null

            val side = minOf(original.width, original.height)
            val left = (original.width - side) / 2
            val top = (original.height - side) / 2
            val miniature = Bitmap.createBitmap(AMBIENT_SIZE, AMBIENT_SIZE, Bitmap.Config.ARGB_8888)
            Canvas(miniature).drawBitmap(
                original,
                Rect(left, top, left + side, top + side),
                Rect(0, 0, AMBIENT_SIZE, AMBIENT_SIZE),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
            ambientMemory.put(key, miniature)
            miniature
        }
    }

    /** Player avatar icon CDN URL on the same `assets2.lxns.net` domain as song jackets. */
    fun playerIconUrl(iconId: Int): String =
        "https://assets2.lxns.net/maimai/icon/$iconId.png"

    /** Isolated cache key for player icons; never collides with `jacket_{baseId}` keys. */
    fun playerIconCacheKey(iconId: Int): String = "player_icon_$iconId"

    // Player Decoration Images (share the memory + disk cache with song covers)
    //
    // Avatar icons, nameplates and frames all persist through this cache
    // (memory + Coil disk cache, isolated by key prefix) instead of being
    // re-fetched over a throwaway session on every B50 render. Candidate
    // URLs are lists so a future Cloudflare R2 mirror can be prepended
    // without changing callers.

    fun playerIconURLs(iconId: Int): List<String> = listOf(playerIconUrl(iconId))

    fun playerPlateCacheKey(plateId: Int): String = "player_plate_$plateId"

    fun playerPlateUrl(plateId: Int): String =
        "https://assets2.lxns.net/maimai/plate/$plateId.png"

    fun playerPlateURLs(plateId: Int): List<String> = listOf(playerPlateUrl(plateId))

    fun playerFrameCacheKey(frameId: Int): String = "player_frame_$frameId"

    fun playerFrameUrl(frameId: Int): String =
        "https://assets2.lxns.net/maimai/frame/$frameId.png"

    fun playerFrameURLs(frameId: Int): List<String> = listOf(playerFrameUrl(frameId))

    suspend fun loadPlayerIconBitmap(context: Context, iconId: Int, deadlineNanos: Long? = null): Bitmap? {
        if (iconId <= 0) return null
        return loadDecorationBitmap(context, playerIconCacheKey(iconId), playerIconURLs(iconId), deadlineNanos)
    }

    suspend fun loadPlayerPlateBitmap(context: Context, plateId: Int, deadlineNanos: Long? = null): Bitmap? {
        if (plateId <= 0) return null
        return loadDecorationBitmap(context, playerPlateCacheKey(plateId), playerPlateURLs(plateId), deadlineNanos)
    }

    suspend fun loadPlayerFrameBitmap(context: Context, frameId: Int): Bitmap? {
        if (frameId <= 0) return null
        return loadDecorationBitmap(context, playerFrameCacheKey(frameId), playerFrameURLs(frameId))
    }

    private fun ImageRequest.Builder.withDeadline(deadlineNanos: Long?): ImageRequest.Builder = apply {
        if (deadlineNanos != null) {
            httpHeaders(NetworkHeaders.Builder().set(DEADLINE_HEADER, deadlineNanos.toString()).build())
        }
    }

    private suspend fun loadDecorationBitmap(
        context: Context,
        cacheKey: String,
        urls: List<String>,
        deadlineNanos: Long? = null
    ): Bitmap? =
        withContext(Dispatchers.IO) {
            if (urls.isEmpty()) return@withContext null
            val appContext = context.applicationContext
            val loader = imageLoader(appContext)
            for (url in urls) {
                try {
                    val request = ImageRequest.Builder(appContext)
                        .data(url)
                        .memoryCacheKey(cacheKey)
                        .diskCacheKey(cacheKey)
                        .withDeadline(deadlineNanos)
                        .build()
                    val result = loader.execute(request)
                    if (result is SuccessResult) {
                        val bmp = result.image.toBitmap()
                        val softwareBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                            bmp.config == Bitmap.Config.HARDWARE
                        ) {
                            bmp.copy(Bitmap.Config.ARGB_8888, false)
                        } else {
                            bmp
                        }
                        if (softwareBmp != null) return@withContext softwareBmp
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Advance to next candidate URL
                }
            }
            null
        }

    // Coil sizes UI images to layout constraints. Only a full-resolution request
    // may occupy the original's memory key. All variants share the same disk bytes.
    internal fun coverMemoryKey(diskKey: String, targetPx: Int?): String = when {
        targetPx == null -> "display:$diskKey"
        targetPx > 0 -> "thumb:$targetPx:$diskKey"
        else -> diskKey
    }

    suspend fun loadCoverBitmap(
        context: Context,
        song: SongData,
        targetPx: Int = 200,
        deadlineNanos: Long? = null
    ): Bitmap? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val loader = imageLoader(appContext)
        val urls = song.coverCandidateUrls
        if (urls.isEmpty()) return@withContext null

        val memKey = coverMemoryKey(song.coverCacheKey, targetPx)
        for (url in urls) {
            try {
                val requestBuilder = ImageRequest.Builder(appContext)
                    .data(url)
                    .memoryCacheKey(memKey)
                    .diskCacheKey(song.coverCacheKey)
                    .withDeadline(deadlineNanos)
                if (targetPx > 0) {
                    requestBuilder.size(Size(targetPx, targetPx))
                }
                val result = loader.execute(requestBuilder.build())
                if (result is SuccessResult) {
                    val bmp = result.image.toBitmap()
                    val softwareBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        bmp.config == Bitmap.Config.HARDWARE
                    ) {
                        bmp.copy(Bitmap.Config.ARGB_8888, false)
                    } else {
                        bmp
                    }
                    if (softwareBmp != null) {
                        return@withContext softwareBmp
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Advance to next candidate CDN URL
            }
        }
        null
    }

    private fun computeDirectorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) {
                total += file.length()
            }
        }
        return total
    }
}

/**
 * Multi-source fallback jacket view that automatically tries [SongData.coverCandidateUrls] in order
 * and falls back to `R.drawable.mmd_song_jacket_placeholder` once candidates are exhausted.
 */
@Composable
fun CoverImageView(
    song: SongData?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    onAmbientCover: ((Bitmap) -> Unit)? = null
) {
    val placeholder = painterResource(R.drawable.mmd_song_jacket_placeholder)
    if (song == null) {
        Image(
            painter = placeholder,
            contentDescription = null,
            contentScale = contentScale,
            modifier = modifier
        )
        return
    }

    val urls = remember(song.id, song.remoteCoverName, song.preferRemoteCover) {
        song.coverCandidateUrls
    }
    var index by remember(song.id, song.remoteCoverName, song.preferRemoteCover) { mutableIntStateOf(0) }

    if (urls.isEmpty() || index >= urls.size) {
        Image(
            painter = placeholder,
            contentDescription = song.title,
            contentScale = contentScale,
            modifier = modifier
        )
        return
    }

    val context = LocalContext.current
    val currentUrl = urls[index]
    val needsAmbientCover = onAmbientCover != null
    val request = remember(context, currentUrl, song.coverCacheKey, needsAmbientCover) {
        ImageRequest.Builder(context)
            .data(currentUrl)
            .memoryCacheKey(CoverImageManager.coverMemoryKey(song.coverCacheKey, targetPx = null))
            .diskCacheKey(song.coverCacheKey)
            .apply { if (needsAmbientCover) allowHardware(false) }
            .crossfade(true)
            .build()
    }

    AsyncImage(
        model = request,
        imageLoader = CoverImageManager.imageLoader(context),
        contentDescription = song.title,
        placeholder = placeholder,
        error = placeholder,
        contentScale = contentScale,
        onSuccess = { state ->
            if (onAmbientCover != null) {
                CoverImageManager.ambientCover(song, state.result.image)?.let(onAmbientCover)
            }
        },
        onError = {
            index = if (index + 1 < urls.size) index + 1 else urls.size
        },
        modifier = modifier
    )
}
