package dev.sorrowrain.maimaidata.bridges

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import dev.sorrowrain.maimaidata.R
import dev.sorrowrain.maimaidata.components.AppEmptyState
import dev.sorrowrain.maimaidata.components.AppInlineButton
import dev.sorrowrain.maimaidata.components.AppPrimaryButton
import dev.sorrowrain.maimaidata.components.AppTopBar
import dev.sorrowrain.maimaidata.components.StatusToastHost
import dev.sorrowrain.maimaidata.components.rememberToastState
import dev.sorrowrain.maimaidata.models.SongData
import dev.sorrowrain.maimaidata.services.CoverImageManager
import dev.sorrowrain.maimaidata.theme.AppTheme
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Saves PNG bitmaps into `Pictures/MaimaiData` via [MediaStore.Images.Media] on [Dispatchers.IO].
 */
object MediaStoreSaver {
    suspend fun saveBitmapToGallery(
        context: Context,
        bitmap: Bitmap,
        displayNamePrefix: String = "MaimaiData"
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val safePrefix = sanitizeFilePrefix(displayNamePrefix)
            val fileName = "${safePrefix}_${System.currentTimeMillis()}.png"
            val resolver = context.contentResolver

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MaimaiData")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }

            val uri = resolver.insert(collection, values)
                ?: throw IOException("无法创建系统相册记录")

            try {
                val exportBitmap = ensureSoftwareBitmap(bitmap)
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        if (!exportBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                            throw IOException("PNG 图片写入失败")
                        }
                        out.flush()
                    } ?: throw IOException("无法打开系统相册写入流")
                } finally {
                    if (exportBitmap !== bitmap) {
                        exportBitmap.recycle()
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val completeValues = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    resolver.update(uri, completeValues, null, null)
                }
            } catch (e: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                if (e is CancellationException) throw e
                throw e
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }
    }
}

/**
 * Shares a PNG [Bitmap] via [FileProvider] (`cacheDir/shared_images`) and Android's system Sharesheet.
 */
object ShareBridge {
    suspend fun shareBitmapAsync(
        context: Context,
        bitmap: Bitmap,
        fileNamePrefix: String = "MaimaiData_B50"
    ): Result<Unit> = runCatching {
        val uri = withContext(Dispatchers.IO) {
            writeSharedBitmapUri(context, bitmap, fileNamePrefix)
        }
        withContext(Dispatchers.Main) {
            launchShareChooser(context, uri, fileNamePrefix)
        }
    }.onFailure { err ->
        if (err is CancellationException) throw err
    }

    private fun writeSharedBitmapUri(
        context: Context,
        bitmap: Bitmap,
        fileNamePrefix: String
    ): Uri {
        val sharedDir = File(context.cacheDir, "shared_images").apply { mkdirs() }
        val now = System.currentTimeMillis()
        sharedDir.listFiles()?.forEach { existing ->
            if (now - existing.lastModified() > 3_600_000L) {
                runCatching { existing.delete() }
            }
        }

        val safePrefix = sanitizeFilePrefix(fileNamePrefix)
        val outFile = File(sharedDir, "${safePrefix}_$now.png")
        val exportBitmap = ensureSoftwareBitmap(bitmap)
        try {
            FileOutputStream(outFile).use { out ->
                if (!exportBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IOException("生成分享图片失败")
                }
                out.flush()
            }
        } finally {
            if (exportBitmap !== bitmap) {
                exportBitmap.recycle()
            }
        }

        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            outFile
        )
    }

    private fun launchShareChooser(
        context: Context,
        uri: Uri,
        label: String
    ) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(label, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, "分享图片").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooser)
    }
}

/**
 * Centralized external browser link opener used by `MainTabView`, `AboutScreen`, and `AcknowledgmentsScreen`.
 */
object ExternalLinkLauncher {
    fun open(context: Context, url: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}

/**
 * Launches Chrome Custom Tabs with brand toolbar color, falling back to `ACTION_VIEW`.
 */
object CustomTabOAuthLauncher {
    fun launch(context: Context, url: String): Boolean {
        val uri = Uri.parse(url)
        return try {
            val colorParams = CustomTabColorSchemeParams.Builder()
                .setToolbarColor(AppTheme.accent.toArgb())
                .build()
            val customTabsIntent = CustomTabsIntent.Builder()
                .setDefaultColorSchemeParams(colorParams)
                .setShowTitle(true)
                .build()
            if (context !is Activity) {
                customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            customTabsIntent.launchUrl(context, uri)
            true
        } catch (_: Exception) {
            ExternalLinkLauncher.open(context, url)
        }
    }
}

/**
 * Interactive pinch-to-zoom (`1.0x`–`4.5x`) around pinch centroid, bounded pan, and double-tap (`1.0x` / `2.5x`).
 */
@Composable
fun ZoomableImageBox(
    modifier: Modifier = Modifier,
    resetKey: Any? = null,
    minScale: Float = 1.0f,
    maxScale: Float = 4.5f,
    doubleTapScale: Float = 2.5f,
    content: @Composable BoxScope.() -> Unit
) {
    val scope = rememberCoroutineScope()
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var animJob by remember { mutableStateOf<Job?>(null) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(resetKey) {
        animJob?.cancel()
        scale = 1f
        offsetX = 0f
        offsetY = 0f
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged { containerSize = it }
            .pointerInput(minScale, maxScale, doubleTapScale) {
                detectTapGestures(
                    onDoubleTap = { tapOffset ->
                        animJob?.cancel()
                        val startScale = scale
                        val startX = offsetX
                        val startY = offsetY
                        val targetScale: Float
                        val targetOffset: Offset
                        if (startScale > 1.05f) {
                            targetScale = 1f
                            targetOffset = Offset.Zero
                        } else {
                            targetScale = doubleTapScale.coerceIn(minScale, maxScale)
                            val centerX = containerSize.width / 2f
                            val centerY = containerSize.height / 2f
                            val rawX = (centerX - tapOffset.x) * (targetScale - 1f)
                            val rawY = (centerY - tapOffset.y) * (targetScale - 1f)
                            targetOffset = clampPanOffset(rawX, rawY, targetScale, containerSize)
                        }
                        animJob = scope.launch {
                            animate(
                                initialValue = 0f,
                                targetValue = 1f,
                                animationSpec = tween(220)
                            ) { progress, _ ->
                                scale = startScale + (targetScale - startScale) * progress
                                offsetX = startX + (targetOffset.x - startX) * progress
                                offsetY = startY + (targetOffset.y - startY) * progress
                            }
                        }
                    }
                )
            }
            .pointerInput(minScale, maxScale) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    animJob?.cancel()
                    val oldScale = scale
                    val newScale = (oldScale * zoom).coerceIn(minScale, maxScale)
                    val scaleRatio = if (oldScale > 0f) newScale / oldScale else 1f
                    val centerX = containerSize.width / 2f
                    val centerY = containerSize.height / 2f
                    val rawX = if (newScale > 1.001f) {
                        (offsetX + centerX - centroid.x) * scaleRatio - (centerX - centroid.x) + pan.x
                    } else {
                        0f
                    }
                    val rawY = if (newScale > 1.001f) {
                        (offsetY + centerY - centroid.y) * scaleRatio - (centerY - centroid.y) + pan.y
                    } else {
                        0f
                    }
                    val clamped = clampPanOffset(rawX, rawY, newScale, containerSize)
                    scale = newScale
                    offsetX = clamped.x
                    offsetY = clamped.y
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offsetX
                    translationY = offsetY
                },
            contentAlignment = Alignment.Center,
            content = content
        )
    }
}

/**
 * Convenience composable rendering a [Bitmap] inside [ZoomableImageBox].
 */
@Composable
fun ZoomableBitmapPreview(
    bitmap: Bitmap,
    contentDescription: String?,
    modifier: Modifier = Modifier
) {
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    ZoomableImageBox(modifier = modifier, resetKey = bitmap) {
        Image(
            bitmap = imageBitmap,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .padding(AppTheme.Space.m)
        )
    }
}

/**
 * Full-screen edge-to-edge black photo preview dialog supporting `1.0x`–`4.5x` pinch-to-zoom,
 * pan, double-tap `1x`/`2.5x` toggle, top bar close button, bottom **保存相册** / **分享** actions,
 * and an internal overlay [StatusToastHost] so save/error toasts remain visible above the dialog.
 */
@Composable
fun PhotoPreviewDialog(
    title: String,
    bitmap: Bitmap?,
    songForCover: SongData? = null,
    fileNamePrefix: String? = null,
    onDismiss: () -> Unit,
    onRegenerate: (() -> Unit)? = null,
    renderProgress: String? = null,
    onCancelRender: (() -> Unit)? = null,
    notice: String? = null,
    bottomAccessory: (@Composable () -> Unit)? = null,
    onSavedToast: (String) -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dialogToast = rememberToastState()
    var fallbackBitmap by remember(songForCover?.id) { mutableStateOf<Bitmap?>(null) }
    var isLoadingCover by remember(songForCover?.id) { mutableStateOf(bitmap == null && songForCover != null) }
    var isSaving by remember { mutableStateOf(false) }
    var isSharing by remember { mutableStateOf(false) }

    val effectiveBitmap = bitmap ?: fallbackBitmap
    val resolvedFilePrefix = fileNamePrefix ?: if (songForCover != null) {
        "MaimaiData_Cover_${songForCover.id}"
    } else {
        "MaimaiData_B50"
    }
    LaunchedEffect(bitmap) { notice?.let { dialogToast.show(it, durationMs = 2200L) } }

    fun performSave(target: Bitmap) {
        if (isSaving) return
        isSaving = true
        scope.launch {
            try {
                MediaStoreSaver.saveBitmapToGallery(
                    context = context,
                    bitmap = target,
                    displayNamePrefix = resolvedFilePrefix
                ).fold(
                    onSuccess = {
                        dialogToast.show("已保存到系统相册", durationMs = 2200L)
                        onSavedToast("已保存到系统相册")
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "保存相册失败"
                        dialogToast.show(msg, isError = true, durationMs = 2500L)
                        onError(msg)
                    }
                )
            } finally {
                isSaving = false
            }
        }
    }

    val legacyWritePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            effectiveBitmap?.let(::performSave)
        } else {
            val msg = "请在系统设置中允许存储权限以保存图片"
            dialogToast.show(msg, isError = true, durationMs = 2500L)
            onError(msg)
        }
    }

    LaunchedEffect(bitmap, songForCover?.id) {
        if (bitmap == null && songForCover != null && fallbackBitmap == null) {
            isLoadingCover = true
            try {
                fallbackBitmap = CoverImageManager.loadCoverBitmap(
                    context = context,
                    song = songForCover,
                    targetPx = 0
                )
            } finally {
                isLoadingCover = false
            }
        } else {
            isLoadingCover = false
        }
    }

    FullScreenBlackDialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            // Zoomable center viewport
            when {
                effectiveBitmap != null -> {
                    ZoomableBitmapPreview(
                        bitmap = effectiveBitmap,
                        contentDescription = "$title，可双击或双指缩放",
                        modifier = Modifier.fillMaxSize()
                    )
                }
                isLoadingCover || songForCover == null -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                    ) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = if (songForCover != null) "正在加载曲绘…" else "正在加载图片…",
                            style = AppTheme.AppTypography.caption,
                            color = Color.White.copy(alpha = 0.75f)
                        )
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BrokenImage,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.55f),
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = "曲绘加载失败，请检查网络连接",
                            style = AppTheme.AppTypography.caption,
                            color = Color.White.copy(alpha = 0.75f)
                        )
                    }
                }
            }

            if (renderProgress != null) {
                Surface(
                    modifier = Modifier.align(Alignment.Center),
                    shape = RoundedCornerShape(AppTheme.Radius.inset),
                    color = Color.Black.copy(alpha = 0.75f),
                    contentColor = Color.White
                ) {
                    Column(
                        modifier = Modifier.padding(AppTheme.Space.m),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                    ) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp))
                        Text(renderProgress, style = AppTheme.AppTypography.captionMono)
                    }
                }
            }

            // Top bar with subtle gradient scrim + title + close button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                        )
                    )
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                    )
                    .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
            ) {
                Text(
                    text = title,
                    style = AppTheme.AppTypography.cardTitle,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (onRegenerate != null) {
                    if (renderProgress != null && onCancelRender != null) {
                        AppInlineButton(title = "取消生成 $renderProgress", tint = Color.White, onClick = onCancelRender)
                    } else {
                        AppInlineButton(title = "重新生成", tint = Color.White, onClick = onRegenerate)
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.14f),
                    contentColor = Color.White
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Bottom overlay: optional accessory bar + 保存相册 & 分享 buttons
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.84f))
                        )
                    )
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                    )
                    .padding(horizontal = AppTheme.pagePadding, vertical = AppTheme.Space.m),
                verticalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
            ) {
                bottomAccessory?.invoke()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.m)
                ) {
                OutlinedButton(
                    onClick = {
                        val target = effectiveBitmap ?: return@OutlinedButton
                        isSharing = true
                        scope.launch {
                            try {
                                ShareBridge.shareBitmapAsync(
                                    context = context,
                                    bitmap = target,
                                    fileNamePrefix = resolvedFilePrefix
                                ).onFailure { err ->
                                    val msg = err.message ?: "分享失败"
                                    dialogToast.show(msg, isError = true, durationMs = 2500L)
                                    onError(msg)
                                }
                            } finally {
                                isSharing = false
                            }
                        }
                    },
                    enabled = effectiveBitmap != null && !isSharing && renderProgress == null,
                    shape = RoundedCornerShape(AppTheme.Radius.button),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color.White.copy(alpha = 0.12f),
                        contentColor = Color.White,
                        disabledContainerColor = Color.White.copy(alpha = 0.05f),
                        disabledContentColor = Color.White.copy(alpha = 0.40f)
                    ),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                    contentPadding = PaddingValues(horizontal = AppTheme.Space.l, vertical = 0.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "分享",
                            style = AppTheme.AppTypography.songTitle
                        )
                    }
                }

                Button(
                    onClick = {
                        val target = effectiveBitmap ?: return@Button
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                            ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.WRITE_EXTERNAL_STORAGE
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            legacyWritePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        } else {
                            performSave(target)
                        }
                    },
                    enabled = effectiveBitmap != null && !isSaving && renderProgress == null,
                    shape = RoundedCornerShape(AppTheme.Radius.button),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AppTheme.accent,
                        contentColor = Color.White,
                        disabledContainerColor = AppTheme.accent.copy(alpha = 0.45f),
                        disabledContentColor = Color.White.copy(alpha = 0.70f)
                    ),
                    contentPadding = PaddingValues(horizontal = AppTheme.Space.l, vertical = 0.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppTheme.Space.s)
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text(
                            text = "保存相册",
                            style = AppTheme.AppTypography.songTitle
                        )
                    }
                }
                }
            }

            // Internal overlay toast above the bottom action bar so feedback is visible inside the Dialog window
            StatusToastHost(
                toastState = dialogToast,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                    )
                    .padding(bottom = if (bottomAccessory != null) 128.dp else 72.dp)
            )
        }
    }
}

/**
 * True full-screen edge-to-edge black dialog (`windowIsFloating = false`) that avoids Compose
 * `Dialog`'s `DialogLayout` height/cutout misalignment on Android 15+ (`targetSdk = 35`) where
 * a floating dialog starts below the display cutout and clips bottom controls off-screen.
 */
@Composable
private fun FullScreenBlackDialog(
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit
) {
    val parentView = LocalView.current
    val parentComposition = rememberCompositionContext()
    val currentContent by rememberUpdatedState(content)
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)

    val dialog = remember(parentView) {
        object : ComponentDialog(parentView.context, R.style.Theme_MaimaiData_FullScreenDialog) {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                window?.let { win ->
                    WindowCompat.setDecorFitsSystemWindows(win, false)
                    win.setLayout(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    win.setDimAmount(0f)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        win.attributes = win.attributes.apply {
                            layoutInDisplayCutoutMode =
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                            fitInsetsTypes = 0
                        }
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        win.attributes = win.attributes.apply {
                            layoutInDisplayCutoutMode =
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        win.isNavigationBarContrastEnforced = false
                    }
                    WindowInsetsControllerCompat(win, win.decorView).apply {
                        isAppearanceLightStatusBars = false
                        isAppearanceLightNavigationBars = false
                    }
                }
                val composeView = ComposeView(context).apply {
                    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                    setParentCompositionContext(parentComposition)
                    setContent { currentContent() }
                }
                setContentView(
                    composeView,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                window?.decorView?.setViewTreeViewModelStoreOwner(
                    parentView.findViewTreeViewModelStoreOwner()
                )
            }
        }.apply {
            setCanceledOnTouchOutside(false)
            setOnCancelListener { currentOnDismiss() }
        }
    }

    DisposableEffect(dialog) {
        dialog.show()
        onDispose {
            dialog.dismiss()
        }
    }
}

private fun clampPanOffset(
    rawX: Float,
    rawY: Float,
    scale: Float,
    size: IntSize
): Offset {
    if (scale <= 1.001f || size.width <= 0 || size.height <= 0) {
        return Offset.Zero
    }
    val maxX = (size.width * (scale - 1f)) / 2f
    val maxY = (size.height * (scale - 1f)) / 2f
    return Offset(
        x = rawX.coerceIn(-maxX, maxX),
        y = rawY.coerceIn(-maxY, maxY)
    )
}

private fun ensureSoftwareBitmap(bitmap: Bitmap): Bitmap {
    return if (bitmap.config == Bitmap.Config.HARDWARE) {
        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
    } else {
        bitmap
    }
}

private fun sanitizeFilePrefix(raw: String): String {
    val cleaned = raw.replace(Regex("[^A-Za-z0-9_\\-]"), "_").trim('_')
    return cleaned.ifEmpty { "MaimaiData" }
}

@Composable
fun QRScannerDialog(onDismiss: () -> Unit, onScan: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hasCamera = remember {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }
    var permissionGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var cameraUnavailable by remember { mutableStateOf(!hasCamera) }
    var permissionDenied by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionGranted = it
        permissionDenied = !it
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && permissionDenied &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            ) {
                permissionDenied = false
                permissionGranted = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        if (hasCamera && !permissionGranted) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    FullScreenBlackDialog(onDismissRequest = onDismiss) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    AppTopBar(title = "扫描玩家二维码", actions = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, contentDescription = "关闭")
                        }
                    })
                }
            ) { padding ->
                Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    if (cameraUnavailable || permissionDenied) {
                        AppEmptyState(
                            icon = Icons.Rounded.CameraAlt,
                            title = "无法使用相机",
                            description = if (permissionDenied) "请在系统设置中允许 Re:MaiData 访问相机" else "此设备暂时无法扫描二维码",
                            action = if (permissionDenied) {
                                {
                                    AppPrimaryButton(title = "前往系统设置", onClick = {
                                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null)))
                                    })
                                }
                            } else null
                        )
                    } else if (permissionGranted) {
                        val previewView = remember { PreviewView(context) }
                        val currentOnScan by rememberUpdatedState(onScan)
                        DisposableEffect(lifecycleOwner, previewView) {
                            val executor = Executors.newSingleThreadExecutor()
                            val cameraFuture = ProcessCameraProvider.getInstance(context)
                            val active = AtomicBoolean(true)
                            val scanned = AtomicBoolean(false)
                            var cameraProvider: ProcessCameraProvider? = null
                            var analysis: ImageAnalysis? = null
                            cameraFuture.addListener({
                                if (active.get()) {
                                    try {
                                        val provider = cameraFuture.get()
                                        cameraProvider = provider
                                        val preview = Preview.Builder().build().also {
                                            it.setSurfaceProvider(previewView.surfaceProvider)
                                        }
                                        val reader = MultiFormatReader().apply {
                                            setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
                                        }
                                        val imageAnalysis = ImageAnalysis.Builder()
                                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                            .build()
                                        analysis = imageAnalysis
                                        imageAnalysis.setAnalyzer(executor) { image ->
                                            try {
                                                val plane = image.planes[0]
                                                val buffer = plane.buffer
                                                val bytes = ByteArray(image.width * image.height)
                                                for (row in 0 until image.height) {
                                                    for (column in 0 until image.width) {
                                                        bytes[row * image.width + column] = buffer.get(row * plane.rowStride + column * plane.pixelStride)
                                                    }
                                                }
                                                val source = PlanarYUVLuminanceSource(bytes, image.width, image.height, 0, 0, image.width, image.height, false)
                                                val result = reader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))
                                                if (scanned.compareAndSet(false, true)) {
                                                    ContextCompat.getMainExecutor(context).execute {
                                                        if (active.get()) currentOnScan(result.text)
                                                    }
                                                }
                                            } catch (_: NotFoundException) {
                                            } finally {
                                                reader.reset()
                                                image.close()
                                            }
                                        }
                                        val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                                            CameraSelector.DEFAULT_BACK_CAMERA
                                        } else {
                                            CameraSelector.DEFAULT_FRONT_CAMERA
                                        }
                                        provider.bindToLifecycle(lifecycleOwner, selector, preview, imageAnalysis)
                                    } catch (_: Exception) {
                                        cameraUnavailable = true
                                    }
                                }
                            }, ContextCompat.getMainExecutor(context))
                            onDispose {
                                active.set(false)
                                analysis?.clearAnalyzer()
                                cameraProvider?.unbindAll()
                                executor.shutdown()
                            }
                        }
                        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}
