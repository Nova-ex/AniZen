package eu.kanade.tachiyomi.data.track.simkl.dto

import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.simkl.SimklMediaType
import eu.kanade.tachiyomi.data.track.simkl.toTrackStatus
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

@Serializable
data class SimklSyncResult(
    val anime: List<SimklSyncItem>? = null,
    val tv: List<SimklSyncItem>? = null,
    val shows: List<SimklSyncItem>? = null,
    val movies: List<SimklSyncItem>? = null,
) {
    // ANZ -->
    fun getFromMediaType(mediaType: SimklMediaType): List<SimklSyncItem>? {
        return when (mediaType) {
            SimklMediaType.ANIME -> anime
            SimklMediaType.TV -> shows ?: tv
            SimklMediaType.MOVIE -> movies
        }
    }
    // ANZ <--

    fun getFromType(type: String): List<SimklSyncItem>? {
        return when (type) {
            "anime" -> anime
            "tv" -> tv
            "movies" -> movies
            "shows" -> shows ?: tv
            else -> throw Exception("Unknown type: $type")
        }
    }
}

@Serializable
data class SimklSyncItem(
    val show: SimklSyncResultItem? = null,
    val movie: SimklSyncResultItem? = null,
    val status: String? = null,
    @SerialName("total_episodes_count")
    val totalEpisodesCount: Long? = null,
    @SerialName("watched_episodes_count")
    val watchedEpisodesCount: Double? = null,
    @SerialName("user_rating")
    val userRating: Int? = null,
) {
    // ANZ -->
    fun getMediaObject(mediaType: SimklMediaType): SimklSyncResultItem? {
        return when (mediaType) {
            SimklMediaType.MOVIE -> movie ?: show
            SimklMediaType.TV, SimklMediaType.ANIME -> show ?: movie
        }
    }

    fun toAnimeTrack(mediaType: SimklMediaType, fallbackStatus: String? = null): Track? {
        val resultData = getMediaObject(mediaType) ?: return null
        val resolvedStatus = status ?: fallbackStatus ?: "plantowatch"

        return Track.create(TrackerManager.SIMKL).apply {
            title = resultData.title
            remote_id = resultData.ids.simkl
            if (mediaType == SimklMediaType.MOVIE) {
                total_episodes = 1L
                last_episode_seen = if (resolvedStatus.equals("completed", ignoreCase = true)) 1.0 else 0.0
            } else {
                total_episodes = totalEpisodesCount ?: 0L
                last_episode_seen = watchedEpisodesCount ?: 0.0
            }
            score = userRating?.toDouble() ?: 0.0
            status = toTrackStatus(resolvedStatus)
            tracking_url = mediaType.trackingUrl(resultData.ids.simkl)
        }
    }
    // ANZ <--

    fun toAnimeTrack(typeName: String, type: String, statusString: String): Track {
        val resultData = getFromType(typeName)

        return Track.create(TrackerManager.SIMKL).apply {
            title = resultData.title
            remote_id = resultData.ids.simkl
            if (typeName != "movie") {
                // ANZ -->
                total_episodes = totalEpisodesCount ?: 0L
                last_episode_seen = watchedEpisodesCount ?: 0.0
                // ANZ <--
            } else {
                total_episodes = 1
                last_episode_seen = if (statusString == "completed") 1.0 else 0.0
            }
            score = userRating?.toDouble() ?: 0.0
            status = toTrackStatus(statusString)
            // ANZ -->
            tracking_url = SimklMediaType.fromTrackingUrl("/$type/${resultData.ids.simkl}")
                .trackingUrl(resultData.ids.simkl)
            // ANZ <--
        }
    }

    fun getFromType(typeName: String): SimklSyncResultItem {
        return when (typeName) {
            "show" -> show!!
            "movie" -> movie!!
            else -> throw Exception("Unknown type: $typeName")
        }
    }
}

@Serializable
data class SimklSyncResultItem(
    val title: String,
    val poster: String? = null,
    val ids: SimklSyncResultIds,
)

@Serializable
// ANZ -->
@OptIn(ExperimentalSerializationApi::class)
data class SimklSyncResultIds(
    @JsonNames("simkl_id")
    val simkl: Long,
)
// ANZ <--
