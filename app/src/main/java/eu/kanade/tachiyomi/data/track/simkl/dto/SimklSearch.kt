package eu.kanade.tachiyomi.data.track.simkl.dto

import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.data.track.simkl.SimklApi.Companion.POSTERS_URL
import eu.kanade.tachiyomi.data.track.simkl.SimklMediaType
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

// ANZ -->
@Serializable
data class SimklSearchResult(
    val ids: SimklSearchResultIds,
    @SerialName("title_romaji")
    val titleRomaji: String? = null,
    @SerialName("title_en")
    val titleEn: String? = null,
    val title: String? = null,
    @SerialName("ep_count")
    val epCount: Long? = null,
    val poster: String? = null,
    val overview: String? = null,
    @SerialName("all_titles")
    val allTitles: List<String>? = null,
    val url: String? = null,
    val status: String? = null,
    val type: String? = null,
    val year: Int? = null,
    val ratings: SimklSearchRatings? = null,
) {
    fun toTrackSearch(mediaType: SimklMediaType): TrackSearch {
        val resolvedTitle = when (mediaType) {
            SimklMediaType.ANIME -> {
                titleRomaji?.takeIf { it.isNotBlank() }
                    ?: title?.takeIf { it.isNotBlank() }
                    ?: titleEn.orEmpty()
            }
            SimklMediaType.TV, SimklMediaType.MOVIE -> {
                title?.takeIf { it.isNotBlank() }
                    ?: titleEn?.takeIf { it.isNotBlank() }
                    ?: titleRomaji.orEmpty()
            }
        }

        val resolvedSummary = buildString {
            val cleanOverview = overview?.trim().orEmpty()
            if (cleanOverview.isNotEmpty()) {
                append(cleanOverview)
            } else if (!allTitles.isNullOrEmpty()) {
                append(allTitles.joinToString("\n", prefix = "All titles:\n"))
            }
        }

        return TrackSearch.create(TrackerManager.SIMKL).apply {
            remote_id = ids.simklId
            title = resolvedTitle
            total_episodes = if (mediaType == SimklMediaType.MOVIE) 1L else (epCount ?: 0L)
            cover_url = poster?.takeIf { it.isNotBlank() }?.let { "$POSTERS_URL${it}_m.jpg" } ?: ""
            summary = resolvedSummary
            tracking_url = mediaType.trackingUrl(ids.simklId)
            publishing_status = this@SimklSearchResult.status?.takeIf { it.isNotBlank() }
                ?: if (mediaType == SimklMediaType.MOVIE) "released" else ""
            publishing_type = mediaType.displayLabel
            start_date = year?.toString() ?: ""
            ratings?.simkl?.rating?.takeIf { it > 0.0 }?.let { score = it }
        }
    }
}

@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class SimklSearchResultIds(
    @SerialName("simkl_id")
    @JsonNames("simkl")
    val simklId: Long,
)

@Serializable
data class SimklSearchRatings(
    val simkl: SimklRatingScore? = null,
)

@Serializable
data class SimklRatingScore(
    val rating: Double? = null,
)
// ANZ <--
