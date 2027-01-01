package dev.sorrowrain.starfold.views

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.sorrowrain.starfold.BuildConfig
import dev.sorrowrain.starfold.bridges.PhotoPreviewDialog
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.CoverImageManager
import dev.sorrowrain.starfold.services.OriginalCoverRequest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Composable
fun CoverZoomDialog(
    song: SongData,
    onDismiss: () -> Unit,
    onSavedToast: (String) -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val request = OriginalCoverRequest(song)
    // A mapping change can replace the preview, but cannot grant a second manual request.
    var nextLoadIsUserInitiated by rememberSaveable { mutableStateOf(true) }
    key(request) {
        var original by remember { mutableStateOf<Bitmap?>(null) }
        var failed by rememberSaveable { mutableStateOf(false) }
        if (original == null && !failed) {
            LaunchedEffect(Unit) {
                val userInitiated = nextLoadIsUserInitiated
                nextLoadIsUserInitiated = false
                val image = try {
                    CoverImageManager.loadOriginalCover(context, request, userInitiated)
                } catch (_: Exception) {
                    null
                }
                currentCoroutineContext().ensureActive()
                if (image == null) failed = true else original = image
            }
        }
        PhotoPreviewDialog(
            title = song.title,
            bitmap = original,
            fileNamePrefix = "${BuildConfig.APP_NAME}_Cover_${request.songId}",
            loadingText = "正在加载原图…",
            onRetryCover = if (failed) {
                {
                    nextLoadIsUserInitiated = true
                    failed = false
                }
            } else null,
            onDismiss = onDismiss,
            onSavedToast = onSavedToast,
            onError = onError
        )
    }
}
