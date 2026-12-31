package dev.sorrowrain.maimaidata.models

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

object LXNSConfiguration {
    const val CLIENT_ID = "9e67172c-d7b9-4bcf-b8a9-185b8afe1b63"
    const val REDIRECT_URI = "maimaidata://oauth/lxns"
    const val CALLBACK_SCHEME = "maimaidata"
    const val SCOPES = "read_player write_player openid profile"
    const val AUTHORIZE_URL = "https://maimai.lxns.net/oauth/authorize"
    const val API_BASE = "https://maimai.lxns.net/api/v0"
}

@Serializable
data class LXNSAPIEnvelope<T>(
    val success: Boolean,
    val code: Int,
    val message: String? = null,
    val data: T? = null
)

@Serializable
data class LXNSOAuthTokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("token_type") val tokenType: String = "Bearer",
    @SerialName("expires_in") val expiresIn: Int = 3600,
    @SerialName("refresh_token") val refreshToken: String? = null,
    val scope: String? = null,
    @SerialName("id_token") val idToken: String? = null
)

@Serializable
data class LXNSOAuthErrorResponse(
    val error: String = "",
    @SerialName("error_description") val errorDescription: String? = null
)

@Serializable
data class LXNSUserInfo(
    val sub: String,
    val name: String? = null,
    @SerialName("preferred_username") val preferredUsername: String? = null
) {
    val displayUsername: String
        get() = preferredUsername?.takeIf { it.isNotEmpty() }
            ?: name?.takeIf { it.isNotEmpty() }
            ?: ""
}

@Serializable
data class LXNSCollectionRef(
    val id: Int = 0
)

/** Trophy reference embedded in the LXNS player payload (`trophy` object). Also the shape of the public trophy metadata endpoint's `data` object. */
@Serializable
data class LXNSTrophy(
    val id: Int = 0,
    val name: String? = null,
    val color: String? = null
)

@Serializable
data class LXNSPlayer(
    val name: String,
    val rating: Int? = null,
    @SerialName("friend_code") val friendCode: Long? = null,
    @SerialName("course_rank") val courseRank: Int? = null,
    @SerialName("class_rank") val classRank: Int? = null,
    @SerialName("upload_time") val uploadTime: String? = null,
    val icon: LXNSCollectionRef? = null,
    @SerialName("name_plate") val namePlate: LXNSCollectionRef? = null,
    val trophy: LXNSTrophy? = null,
    val frame: LXNSCollectionRef? = null,
    val star: Int? = null
) {
    /**
     * Decoration carried by this player payload. Non-positive asset ids and
     * blank trophy name/color are treated as absent (callers retain prior
     * same-account values for absent fields); ranks pass through as-is.
     */
    val decoration: PlayerDecoration
        get() {
            fun positiveId(value: Int?): Int? = value?.takeIf { it > 0 }
            fun cleaned(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }
            val trophyId = positiveId(trophy?.id)
            return PlayerDecoration(
                iconId = positiveId(icon?.id),
                nameplateId = positiveId(namePlate?.id),
                trophyId = trophyId,
                courseRank = courseRank,
                classRank = classRank,
                trophyName = if (trophyId == null) null else cleaned(trophy?.name),
                trophyColor = if (trophyId == null) null else cleaned(trophy?.color),
                frameId = positiveId(frame?.id),
                totalAwake = star
            )
        }
}

/**
 * `POST /api/v0/user/maimai/player` body. Every field is optional and
 * omitted when `null`, so a partial local profile never clears cloud fields.
 */
@Serializable
data class LXNSPlayerProfilePayload(
    val name: String? = null,
    val rating: Int? = null,
    @SerialName("course_rank") val courseRank: Int? = null,
    @SerialName("class_rank") val classRank: Int? = null,
    val star: Int? = null,
    val icon: LXNSCollectionRef? = null,
    @SerialName("name_plate") val namePlate: LXNSCollectionRef? = null,
    val frame: LXNSCollectionRef? = null,
    val trophy: LXNSCollectionRef? = null
) {
    val isEmpty: Boolean
        get() = name == null && rating == null && courseRank == null && classRank == null &&
            star == null && icon == null && namePlate == null && frame == null && trophy == null
}

@Serializable
data class LXNSScore(
    val id: Int,
    @SerialName("song_name") val songName: String? = null,
    val level: String? = null,
    @SerialName("level_index") val levelIndex: Int,
    val achievements: Double,
    val fc: String? = null,
    val fs: String? = null,
    @SerialName("dx_score") val dxScore: Int? = null,
    @SerialName("dx_rating") val dxRating: Double? = null,
    val rate: String? = null,
    val type: String
)

@Serializable
data class LXNSSongListResponse(
    val songs: List<LXNSSong>,
    val versions: List<LXNSVersion>
)

@Serializable
data class LXNSVersion(
    val id: Int,
    val title: String,
    val version: Int
)

@Serializable
data class LXNSSong(
    val id: Int,
    val title: String,
    val artist: String,
    val genre: String,
    val bpm: Int,
    val version: Int,
    @SerialName("release_date") val releaseDate: String? = null,
    val locked: Boolean? = null,
    val disabled: Boolean? = null,
    val difficulties: LXNSSongDifficulties
)

@Serializable
data class LXNSSongDifficulties(
    val standard: List<LXNSSongDifficulty>,
    val dx: List<LXNSSongDifficulty>,
    val utage: List<LXNSSongDifficultyUtage>? = null
)

@Serializable
data class LXNSSongDifficulty(
    val type: String,
    val difficulty: Int,
    val level: String,
    @SerialName("level_value") val levelValue: Double,
    @SerialName("note_designer") val noteDesigner: String? = null,
    val version: Int? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    val notes: LXNSNotes? = null
)

@Serializable
data class LXNSNotes(
    val total: Int? = null,
    val tap: Int? = null,
    val hold: Int? = null,
    val slide: Int? = null,
    val touch: Int? = null,
    @SerialName("break") val breakCount: Int? = null
) {
    val sdArray: List<Int>
        get() = listOf(tap ?: 0, hold ?: 0, slide ?: 0, breakCount ?: 0)

    val dxArray: List<Int>
        get() = listOf(tap ?: 0, hold ?: 0, slide ?: 0, touch ?: 0, breakCount ?: 0)
}

@Serializable(with = LXNSUtageNotesSerializer::class)
sealed class LXNSUtageNotes {
    data class Single(val notes: LXNSNotes) : LXNSUtageNotes()
    data class Buddy(val left: LXNSNotes, val right: LXNSNotes) : LXNSUtageNotes()
}

object LXNSUtageNotesSerializer : KSerializer<LXNSUtageNotes> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("LXNSUtageNotes")

    override fun deserialize(decoder: Decoder): LXNSUtageNotes {
        val jsonDecoder = decoder as? JsonDecoder
            ?: return LXNSUtageNotes.Single(LXNSNotes())
        val obj = jsonDecoder.decodeJsonElement() as? JsonObject
            ?: return LXNSUtageNotes.Single(LXNSNotes())
        val json = jsonDecoder.json
        val leftEl = obj["left"] as? JsonObject
        val rightEl = obj["right"] as? JsonObject
        if (leftEl != null && rightEl != null) {
            return LXNSUtageNotes.Buddy(
                left = json.decodeFromJsonElement(leftEl),
                right = json.decodeFromJsonElement(rightEl)
            )
        }
        return LXNSUtageNotes.Single(json.decodeFromJsonElement(obj))
    }

    override fun serialize(encoder: Encoder, value: LXNSUtageNotes) {
        val jsonEncoder = encoder as JsonEncoder
        val json = jsonEncoder.json
        val element = when (value) {
            is LXNSUtageNotes.Single -> json.encodeToJsonElement(value.notes)
            is LXNSUtageNotes.Buddy -> buildJsonObject {
                put("left", json.encodeToJsonElement(value.left))
                put("right", json.encodeToJsonElement(value.right))
            }
        }
        jsonEncoder.encodeJsonElement(element)
    }
}

@Serializable
data class LXNSSongDifficultyUtage(
    val type: String,
    val difficulty: Int,
    val level: String,
    @SerialName("level_value") val levelValue: Double? = null,
    @SerialName("note_designer") val noteDesigner: String? = null,
    val version: Int? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    val kanji: String? = null,
    val description: String? = null,
    @SerialName("is_buddy") val isBuddy: Boolean? = null,
    val notes: LXNSUtageNotes? = null
)

@Serializable
data class LXNSAliasListResponse(
    val aliases: List<LXNSAliasEntry>
)

@Serializable
data class LXNSAliasEntry(
    @SerialName("song_id") val songId: Int,
    val aliases: List<String>
)

@Serializable
data class LXNSPlateListResponse(
    val plates: List<LXNSPlate>
)

@Serializable
data class LXNSPlate(
    val id: Int,
    val name: String,
    val description: String? = null,
    val genre: String? = null,
    val required: List<LXNSPlateRequirement>? = null
)

@Serializable
data class LXNSPlateRequirement(
    val difficulties: List<Int>? = null,
    val rate: String? = null,
    val fc: String? = null,
    val fs: String? = null,
    val songs: List<LXNSPlateRequiredSong>? = null
)

@Serializable
data class LXNSPlateRequiredSong(
    val id: Int,
    val title: String? = null,
    val type: String
)

@Serializable
data class CNPlateCatalog(
    @SerialName("updated_at") val updatedAt: String,
    val groups: List<CNPlateRuleGroup>
)

@Serializable
data class CNPlateRuleGroup(
    val id: String,
    val title: String,
    @SerialName("version_asset") val versionAsset: String,
    val badges: List<String>,
    @SerialName("basic_to_master_song_ids") val basicToMasterSongIds: List<Int>,
    @SerialName("remaster_song_ids") val remasterSongIds: List<Int>
) {
    val resolvedVersionAsset: String
        get() = if (id == "真") "maimai" else versionAsset
}

data class PlateCheckScope(
    val id: String,
    val title: String,
    val versionAsset: String,
    val rule: Rule,
    val goal: Goal = Goal.STANDARD,
    val hasJiangBadge: Boolean = true
) {
    enum class Goal {
        STANDARD,
        CLEAR
    }

    sealed class Rule {
        data class ExplicitIds(
            val basicToMaster: Set<Int>,
            val remaster: Set<Int>
        ) : Rule()

        data class Versions(
            val includedVersions: Set<String>,
            val excludedIds: Set<Int> = emptySet(),
            val excludedStandardTitles: Set<String> = emptySet(),
            val sdRemasterIds: Set<Int>? = null,
            val sdRemasterFallbackTitles: Set<String> = emptySet()
        ) : Rule()
    }

    val supportsRemaster: Boolean
        get() = when (val r = rule) {
            is Rule.ExplicitIds -> r.remaster.isNotEmpty()
            is Rule.Versions -> r.sdRemasterIds != null
        }

    fun contains(song: SongData, difficulty: DifficultyType): Boolean {
        if (difficulty.rawValue !in 0..4 || song.isUtage || song.isDisabled == true || song.charts.size <= difficulty.rawValue) {
            return false
        }
        return when (val r = rule) {
            is Rule.ExplicitIds -> {
                val target = if (difficulty == DifficultyType.REMASTER) r.remaster else r.basicToMaster
                song.numericId > 0 && song.numericId in target
            }
            is Rule.Versions -> {
                if (song.numericId > 0 && song.numericId in r.excludedIds) return false
                if (!song.isDX && song.title in r.excludedStandardTitles) return false
                if (song.basicInfo.from !in r.includedVersions) return false
                if (difficulty == DifficultyType.REMASTER) {
                    val sdIds = r.sdRemasterIds ?: return false
                    if (song.numericId > 0) {
                        song.numericId in sdIds
                    } else {
                        !song.isDX && song.title in r.sdRemasterFallbackTitles
                    }
                } else {
                    true
                }
            }
        }
    }

    companion object {
        val fallback = PlateCheckScope(
            id = "default",
            title = "真 · maimai ~ PLUS",
            versionAsset = "maimai",
            rule = Rule.ExplicitIds(basicToMaster = emptySet(), remaster = emptySet()),
            goal = Goal.STANDARD,
            hasJiangBadge = false
        )

        /** An official CN group replaces its temporary current_<version> entry. */
        fun restore(savedId: String?, scopes: List<PlateCheckScope>): PlateCheckScope {
            val first = scopes.firstOrNull() ?: fallback
            if (savedId == null) return first
            scopes.firstOrNull { it.id == savedId }?.let { return it }
            val prefix = "current_"
            if (!savedId.startsWith(prefix)) return first
            val asset = MaimaiConstants.cnVersionAsset(savedId.removePrefix(prefix)) ?: return first
            return scopes.firstOrNull { it.versionAsset == asset } ?: first
        }
    }
}
