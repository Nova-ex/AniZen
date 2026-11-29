// ANZ -->
package eu.kanade.tachiyomi.data.track.simkl.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SimklShowDetails(
    val title: String? = null,
    val year: Int? = null,
    @SerialName("total_episodes")
    val totalEpisodes: Long? = null,
    val status: String? = null,
    val overview: String? = null,
    val poster: String? = null,
    val ids: SimklSyncResultIds? = null,
)

@Serializable
data class SimklEpisode(
    val season: Int? = null,
    val episode: Int? = null,
    val type: String? = null,
    val title: String? = null,
    val aired: Boolean? = null,
)
// ANZ <--
