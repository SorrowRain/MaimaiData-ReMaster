package dev.sorrowrain.starfold.views

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import dev.sorrowrain.starfold.bridges.PhotoPreviewDialog
import dev.sorrowrain.starfold.models.SongData
import dev.sorrowrain.starfold.services.CatalogAssetChanges

@Composable
fun CoverZoomDialog(
    song: SongData,
    onDismiss: () -> Unit,
    onSavedToast: (String) -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val revision = CatalogAssetChanges.coverRevision.collectAsState().value
    // Keep the dialog, zoom state and in-flight exports alive across cache updates.
    key(song.id, song.remoteCoverName, song.preferRemoteCover) {
        PhotoPreviewDialog(
            title = song.title,
            bitmap = null,
            songForCover = song,
            coverRevision = revision,
            onDismiss = onDismiss,
            onSavedToast = onSavedToast,
            onError = onError
        )
    }
}
