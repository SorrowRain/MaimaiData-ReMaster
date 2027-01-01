package dev.sorrowrain.starfold.services

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import coil3.Image as CoilImage
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import dev.sorrowrain.starfold.R
import dev.sorrowrain.starfold.models.SongData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

internal data class CatalogImageRequest<T>(val identity: T, val revision: Long)

internal data class CatalogImageSource(val kind: String, val id: String) {
    // During a partial rollout the same release may yield a previous known-good image.
    fun memoryKey(revision: Long, original: Boolean, bytes: ByteArray): String {
        val digest = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
        return "catalog:$revision:${if (original) "original" else "thumb"}:$kind:$digest:$id"
    }

    companion object {
        fun covers(song: SongData): List<CatalogImageSource> {
            val jacket = song.domesticJacketId?.let { CatalogImageSource("jacket", it.toString()) }
            val overseas = song.coverFileName?.let { CatalogImageSource("overseas", it) }
            return listOfNotNull(jacket, overseas)
        }

        // The same request copy drives the list, zoom, exports and fallback URLs.
        suspend fun artwork(
            song: SongData, preferOverseas: suspend (String, String) -> Boolean = CatalogAssets::needsOverseasCover
        ): SongData {
            val id = song.domesticJacketId ?: return song
            val file = song.coverFileName ?: return song
            return if (preferOverseas(file, id.toString())) song.copy(preferRemoteCover = true) else song
        }

        // Keep the preferred artwork even when only its thumbnail is available offline.
        suspend fun <T : Any> resolve(
            sources: List<CatalogImageSource>,
            original: Boolean,
            preview: (suspend (T) -> Unit)? = null,
            fetch: suspend (CatalogImageSource, Boolean) -> T?,
            legacy: suspend () -> T?
        ): T? {
            val context = currentCoroutineContext()
            for (source in sources) {
                context.ensureActive()
                var thumbnail: T? = null
                if (original && preview != null) {
                    thumbnail = fetch(source, false)
                    context.ensureActive()
                    if (thumbnail != null) preview(thumbnail)
                }
                context.ensureActive()
                val image = fetch(source, original) ?: thumbnail
                context.ensureActive()
                if (image != null) return image
                if (original && preview == null) {
                    val fallback = fetch(source, false)
                    context.ensureActive()
                    if (fallback != null) return fallback
                }
            }
            context.ensureActive()
            return legacy().also { context.ensureActive() }
        }
    }
}

/** The original app included the exact URL in every Coil key, even for overseas filename stems. */
internal class LegacyImagePlan(private val source: CatalogImageSource, private val urls: List<String>) {
    fun diskKey(url: String): String {
        val identity = when (source.kind) {
            "jacket" -> "jacket_${source.id}"
            "overseas" -> "overseas_${source.id}"
            else -> "player_${source.kind}_${source.id}"
        }
        return CoverImageManager.candidateDiskKey(identity, url)
    }

    suspend fun <T : Any> resolve(
        revision: Long,
        read: suspend (key: String, stableKey: String) -> T?,
        download: suspend (url: String, stableKey: String) -> T?
    ): T? {
        val context = currentCoroutineContext()
        // A cached second choice must win before any origin is contacted.
        for (url in urls) {
            context.ensureActive()
            val stable = diskKey(url)
            read(stable, stable)?.let { return it }
            if (source.kind == "overseas") {
                // A stem alone is ambiguous. Old Coil keys also include the full, escaped URL.
                val stem = source.id.substringBeforeLast('.').ifEmpty { source.id }
                read(CoverImageManager.candidateDiskKey("jacket_remote_$stem", url), stable)?.let { return it }
            }
            // Interim catalog builds keyed the URL by the active release (zero before installation).
            read(CoverImageManager.candidateDiskKey("legacy:$revision", url), stable)?.let { return it }
            if (revision != 0L) read(CoverImageManager.candidateDiskKey("legacy:0", url), stable)?.let { return it }
        }
        for (url in urls) {
            context.ensureActive()
            download(url, diskKey(url))?.let { return it }
        }
        return null
    }
}

/** A replacement loader must not open the same directory until its predecessor is completely closed. */
internal class LegacyImageLoaders<T : Any> {
    @Volatile private var generation = 0L
    @Volatile var current: T? = null
        private set

    @Synchronized
    fun acquire(create: (Long) -> T): T = current ?: create(generation).also { current = it }

    fun <R : Closeable> request(epoch: Long, execute: () -> R): R {
        if (generation != epoch) throw IOException("Image cache cleared")
        val response = execute()
        if (generation != epoch) {
            response.close()
            throw IOException("Image cache cleared")
        }
        return response
    }

    @Synchronized
    fun clear(dispose: (T?) -> Unit) {
        generation++
        val old = current
        current = null
        dispose(old)
    }
}

/** CatalogAssets owns verified disk bytes. Coil caches decoded pixels and isolated legacy downloads. */
object CoverImageManager {
    private const val DISK_CACHE_DIR = "song_covers"
    internal const val MAX_DISK_CACHE_BYTES = 64L * 1024L * 1024L
    private const val AMBIENT_SIZE = 24
    private const val DEADLINE_HEADER = "X-Internal-Image-Deadline"

    private val loaders = LegacyImageLoaders<ImageLoader>()

    private val coverHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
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

    fun imageLoader(context: Context): ImageLoader =
        loaders.acquire { epoch -> buildImageLoader(context.applicationContext, epoch) }

    private fun buildImageLoader(appContext: Context, epoch: Long): ImageLoader {
        val legacyClient = coverHttpClient.newBuilder().addInterceptor { chain ->
            loaders.request(epoch) { chain.proceed(chain.request()) }
        }.build()
        val cacheDir = File(appContext.cacheDir, DISK_CACHE_DIR)
        return ImageLoader.Builder(appContext)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = {
                    Call.Factory { request ->
                        val deadline = request.header(DEADLINE_HEADER)?.toLongOrNull()
                        val cleanRequest = if (deadline == null) request else request.newBuilder().removeHeader(DEADLINE_HEADER).build()
                        legacyClient.newCall(cleanRequest).also { call ->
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
            .build()
    }

    fun cacheSizeBytes(context: Context): Long = synchronized(loaders) {
        val loaderSize = loaders.current?.diskCache?.size
        loaderSize?.takeIf { it > 0L } ?: computeDirectorySize(File(context.applicationContext.cacheDir, DISK_CACHE_DIR))
    }

    fun clearCache(context: Context) {
        val appContext = context.applicationContext
        loaders.clear { old ->
            // Close the disk cache explicitly. A call already consuming a response body
            // must not acquire an editor after the cache directory has been deleted.
            old?.diskCache?.shutdown()
            old?.shutdown()
            File(appContext.cacheDir, DISK_CACHE_DIR).deleteRecursively()
        }
    }

    /** The detail header owns the miniature for the lifetime of the displayed cover. */
    fun ambientCover(original: Bitmap): Bitmap {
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
        return miniature
    }

    /** Player avatar icon CDN URL on the same `assets2.lxns.net` domain as song jackets. */
    fun playerIconUrl(iconId: Int): String =
        "https://assets2.lxns.net/maimai/icon/$iconId.png"

    fun playerIconURLs(iconId: Int): List<String> = listOf(playerIconUrl(iconId))

    fun playerPlateUrl(plateId: Int): String =
        "https://assets2.lxns.net/maimai/plate/$plateId.png"

    fun playerPlateURLs(plateId: Int): List<String> = listOf(playerPlateUrl(plateId))

    suspend fun loadPlayerIconBitmap(context: Context, iconId: Int, deadlineNanos: Long? = null): Bitmap? {
        if (iconId <= 0) return null
        return loadImage(context, listOf(CatalogImageSource("icon", iconId.toString())), 200, deadlineNanos) {
            playerIconURLs(iconId)
        }
    }

    suspend fun loadPlayerPlateBitmap(context: Context, plateId: Int, deadlineNanos: Long? = null): Bitmap? {
        if (plateId <= 0) return null
        return loadImage(
            context, listOf(CatalogImageSource("plate", plateId.toString())), 0, deadlineNanos, original = false
        ) { playerPlateURLs(plateId) }
    }

    private fun ImageRequest.Builder.withDeadline(deadlineNanos: Long?): ImageRequest.Builder = apply {
        if (deadlineNanos != null) {
            httpHeaders(NetworkHeaders.Builder().set(DEADLINE_HEADER, deadlineNanos.toString()).build())
        }
    }

    // Offscreen renderers draw into a software Canvas, including on cache hits.
    private fun CoilImage.toSoftwareBitmap(): Bitmap? {
        val bitmap = toBitmap()
        return if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            bitmap
        }
    }

    private suspend fun ImageLoader.executeBitmap(request: ImageRequest): Bitmap? = try {
        (execute(request) as? SuccessResult)?.image?.toSoftwareBitmap()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Decoding can fail even after a successful download. Advance to the next candidate.
        null
    }

    // A successful HTTP response may contain an HTML error page. Coil can
    // cache the bytes before decoding, so isolate candidates on disk.
    internal fun candidateDiskKey(cacheKey: String, url: String): String = "$cacheKey|$url"

    // Only legacy requests share original disk bytes across decoded sizes.
    internal fun coverMemoryKey(diskKey: String, targetPx: Int): String =
        if (targetPx > 0) "thumb:$targetPx:$diskKey" else diskKey

    suspend fun loadCoverBitmap(
        context: Context,
        song: SongData,
        targetPx: Int = 200,
        deadlineNanos: Long? = null,
        preview: (suspend (Bitmap) -> Unit)? = null
    ): Bitmap? {
        val selected = CatalogImageSource.artwork(song)
        return loadImage(context, CatalogImageSource.covers(selected), targetPx, deadlineNanos, preview = preview) {
            selected.coverCandidateUrls
        }
    }

    /** Give a slow export a final chance to find a local thumbnail without retrying legacy hosts. */
    suspend fun catalogThumbnail(context: Context, song: SongData): Bitmap? =
        loadImage(context, CatalogImageSource.covers(CatalogImageSource.artwork(song)), 200, deadlineNanos = null) { emptyList() }

    private suspend fun loadImage(
        context: Context,
        sources: List<CatalogImageSource>,
        targetPx: Int,
        deadlineNanos: Long?,
        original: Boolean = targetPx <= 0,
        preview: (suspend (Bitmap) -> Unit)? = null,
        legacyUrls: () -> List<String>
    ): Bitmap? {
        if (sources.isEmpty()) return null
        val appContext = context.applicationContext
        val loader = loaders.current ?: withContext(Dispatchers.IO) { imageLoader(appContext) }
        val revision = CatalogAssets.revision()
        return CatalogImageSource.resolve(
            sources, original, preview,
            fetch = { source, full ->
                withContext(Dispatchers.IO) {
                    if (loader !== loaders.current) return@withContext null
                    val mappedFrom = if (source.kind == "jacket") sources.firstOrNull { it.kind == "overseas" }?.id else null
                    val bytes = CatalogAssets.image(source.kind, source.id, full, mappedFrom) ?: return@withContext null
                    currentCoroutineContext().ensureActive()
                    if (loader !== loaders.current) return@withContext null
                    val request = ImageRequest.Builder(appContext)
                        .data(bytes)
                        .allowHardware(false)
                        .size(Size.ORIGINAL)
                        .memoryCacheKey(source.memoryKey(revision, full, bytes))
                        .diskCachePolicy(CachePolicy.DISABLED)
                        .build()
                    loader.executeBitmap(request)
                }
            },
            legacy = {
                withContext(Dispatchers.IO) {
                    val plan = LegacyImagePlan(sources.first(), legacyUrls())
                    val size = if (targetPx > 0) Size(targetPx, targetPx) else Size.ORIGINAL
                    plan.resolve(
                        revision,
                        read = { key, stable ->
                            readLegacyImage(loader, appContext, key, stable, targetPx, size, revision)
                        },
                        download = download@{ url, stable ->
                            if (loader !== loaders.current) return@download null
                            val request = ImageRequest.Builder(appContext)
                                .data(url)
                                .allowHardware(false)
                                .memoryCacheKey(coverMemoryKey("$revision:$stable", targetPx))
                                .diskCacheKey(stable)
                                .diskCachePolicy(CachePolicy.WRITE_ONLY)
                                .withDeadline(deadlineNanos)
                                .size(size)
                                .build()
                            loader.executeBitmap(request)
                        }
                    )
                }
            }
        )?.takeIf { loader === loaders.current }
    }

    private suspend fun readLegacyImage(
        loader: ImageLoader, context: Context, key: String, stable: String,
        targetPx: Int, size: Size, revision: Long
    ): Bitmap? {
        if (loader !== loaders.current) return null
        val disk = loader.diskCache ?: return null
        return try {
            disk.openSnapshot(key)?.use { snapshot ->
                val request = ImageRequest.Builder(context)
                    .data(snapshot.data.toFile())
                    .allowHardware(false)
                    .memoryCacheKey(coverMemoryKey("$revision:$key", targetPx))
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .size(size)
                    .build()
                val image = loader.executeBitmap(request) ?: return@use null
                if (key != stable) synchronized(loaders) {
                    if (loader === loaders.current) promote(disk, snapshot, stable)
                }
                image
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // A corrupt or concurrently closed entry must not block a later candidate.
        }
    }

    private fun promote(disk: DiskCache, source: DiskCache.Snapshot, stable: String) {
        val editor = runCatching { disk.openEditor(stable) }.getOrNull() ?: return
        try {
            source.data.toFile().copyTo(editor.data.toFile(), overwrite = true)
            source.metadata.toFile().copyTo(editor.metadata.toFile(), overwrite = true)
            editor.commit()
        } catch (_: IOException) {
            runCatching { editor.abort() } // A full disk need not discard the existing usable image.
        }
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

@Composable
fun CoverImageView(
    song: SongData?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    upgradeToOriginal: Boolean = false,
    onAmbientCover: ((Bitmap) -> Unit)? = null
) {
    val context = LocalContext.current
    val revision by CatalogAssetChanges.coverRevision.collectAsState()
    val ambient by rememberUpdatedState(onAmbientCover)
    val sources = remember(song?.id, song?.remoteCoverName, song?.preferRemoteCover) {
        song?.let { CatalogImageSource.covers(it) }
    }
    val request = CatalogImageRequest(sources, revision)
    var image by remember(song?.id, request, upgradeToOriginal) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(context, song?.id, request, upgradeToOriginal) {
        if (song == null) return@LaunchedEffect
        val fetched = if (upgradeToOriginal) {
            CoverImageManager.loadCoverBitmap(context, song, targetPx = 0) { preview ->
                image = preview
                ambient?.invoke(CoverImageManager.ambientCover(preview))
            }
        } else {
            CoverImageManager.loadCoverBitmap(context, song)
        }
        currentCoroutineContext().ensureActive()
        if (fetched != null) {
            if (image == null) ambient?.invoke(CoverImageManager.ambientCover(fetched))
            image = fetched
        }
    }

    val displayed = image
    if (displayed == null) {
        Image(
            painter = painterResource(R.drawable.song_jacket_placeholder),
            contentDescription = song?.title,
            contentScale = contentScale,
            modifier = modifier
        )
    } else {
        Image(
            bitmap = remember(displayed) { displayed.asImageBitmap() },
            contentDescription = song?.title,
            contentScale = contentScale,
            modifier = modifier
        )
    }
}
