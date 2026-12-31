package dev.sorrowrain.maimaidata.services

import android.content.Context
import android.graphics.Typeface
import java.util.Locale

/**
 * Fonts used only by the CiRCLE Best50 renderer (never for the app UI).
 *
 * - Rounded text (titles/names/footer) uses the Android bold sans-serif
 *   typeface (粗体无衬线), matching the former iOS system bold rounded font.
 * - `Torus-SemiBold.otf` stays bundled under `assets/fonts/` for B50
 *   number rendering.
 */
object Best50Fonts {
    const val TORUS_POST_SCRIPT_NAME = "Torus-SemiBold"
    const val TORUS_FILE_NAME = "Torus-SemiBold.otf"

    /// Asset path of the bundled Torus font inside `assets/fonts/`.
    const val TORUS_ASSET_PATH = "fonts/Torus-SemiBold.otf"

    @Volatile
    private var cachedTorusTypeface: Typeface? = null

    /// Bundled Torus SemiBold typeface from `assets/fonts/Torus-SemiBold.otf`,
    /// falling back to bold system sans-serif when the asset is unavailable.
    fun torusTypeface(context: Context): Typeface {
        cachedTorusTypeface?.let { return it }
        val loaded = try {
            Typeface.createFromAsset(context.applicationContext.assets, TORUS_ASSET_PATH)
        } catch (_: Exception) {
            null
        } ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        cachedTorusTypeface = loaded
        return loaded
    }

    val hanLocale: Locale = Locale.SIMPLIFIED_CHINESE

    /// Chinese/rounded text: Android bold sans-serif （粗体无衬线）.
    fun hanTypeface(): Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
}
