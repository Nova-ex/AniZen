package eu.kanade.tachiyomi.data.track.simkl

import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklEpisode

// ANZ -->
enum class SimklMediaType(
    val urlSegment: String,
    val searchEndpoint: String,
    val syncListKey: String,
    val allItemsEndpoint: String,
    val itemObjectKey: String,
    val displayLabel: String,
) {
    ANIME(
        urlSegment = "anime",
        searchEndpoint = "anime",
        syncListKey = "shows",
        allItemsEndpoint = "anime",
        itemObjectKey = "show",
        displayLabel = "Anime",
    ),
    TV(
        urlSegment = "tv",
        searchEndpoint = "tv",
        syncListKey = "shows",
        allItemsEndpoint = "shows",
        itemObjectKey = "show",
        displayLabel = "TV Show",
    ),
    MOVIE(
        urlSegment = "movies",
        searchEndpoint = "movie",
        syncListKey = "movies",
        allItemsEndpoint = "movies",
        itemObjectKey = "movie",
        displayLabel = "Movie",
    ),
    ;

    fun trackingUrl(simklId: Long): String = "https://simkl.com/$urlSegment/$simklId"

    companion object {
        fun fromTrackingUrl(trackingUrl: String?): SimklMediaType {
            val normalized = trackingUrl.orEmpty().lowercase()
            return when {
                normalized.contains("/movies/") || normalized.contains("/movie/") -> MOVIE
                normalized.contains("/tv/") || normalized.contains("/shows/") || normalized.contains("/show/") -> TV
                else -> ANIME
            }
        }
    }
}

data class SimklSeasonEpisodes(
    val seasonNumber: Int,
    val episodeNumbers: List<Int>,
)

/**
 * Maps AniZen's linear [watchedCount] (1-based count of episodes watched) onto Simkl's
 * multi-season structure using regular episodes fetched from `/tv/episodes/{id}?extended=full`.
 * Specials (`type == "special"` or season <= 0) are excluded.
 */
fun mapLinearEpisodeCountToSeasons(
    episodes: List<SimklEpisode>,
    watchedCount: Int,
): List<SimklSeasonEpisodes> {
    if (watchedCount <= 0) return emptyList()

    val regularEpisodes = episodes
        .filter { ep ->
            val season = ep.season
            val number = ep.episode
            ep.type?.equals("special", ignoreCase = true) != true &&
                season != null &&
                season > 0 &&
                number != null &&
                number > 0
        }
        .distinctBy { it.season!! to it.episode!! }
        .sortedWith(compareBy<SimklEpisode> { it.season!! }.thenBy { it.episode!! })

    if (regularEpisodes.isEmpty()) {
        return listOf(
            SimklSeasonEpisodes(
                seasonNumber = 1,
                episodeNumbers = (1..watchedCount).toList(),
            ),
        )
    }

    val watchedEpisodes = regularEpisodes.take(watchedCount)
    val grouped = linkedMapOf<Int, MutableList<Int>>()
    for (ep in watchedEpisodes) {
        grouped.getOrPut(ep.season!!) { mutableListOf() }.add(ep.episode!!)
    }

    val remaining = watchedCount - watchedEpisodes.size
    if (remaining > 0) {
        val lastSeason = regularEpisodes.last().season!!
        val lastEpisodeNum = regularEpisodes.last().episode!!
        val list = grouped.getOrPut(lastSeason) { mutableListOf() }
        for (offset in 1..remaining) {
            list.add(lastEpisodeNum + offset)
        }
    }

    return grouped.entries.map { (seasonNum, epNums) ->
        SimklSeasonEpisodes(seasonNumber = seasonNum, episodeNumbers = epNums)
    }
}

fun collectSeasonNumbers(
    episodes: List<SimklEpisode>,
    mappedSeasons: List<SimklSeasonEpisodes>,
): List<Int> {
    val seasons = sortedSetOf<Int>()
    episodes.forEach { ep ->
        val season = ep.season
        if (ep.type?.equals("special", ignoreCase = true) != true && season != null && season > 0) {
            seasons.add(season)
        }
    }
    mappedSeasons.forEach { seasons.add(it.seasonNumber) }
    if (seasons.isEmpty()) {
        seasons.add(1)
    }
    return seasons.toList()
}

fun Track.toSimklStatus(mediaType: SimklMediaType = SimklMediaType.fromTrackingUrl(tracking_url)): String {
    if (mediaType == SimklMediaType.MOVIE) {
        return when (status) {
            Simkl.COMPLETED -> "completed"
            Simkl.NOT_INTERESTING -> "notinteresting"
            Simkl.PLAN_TO_WATCH, Simkl.WATCHING, Simkl.ON_HOLD -> "plantowatch"
            else -> "plantowatch"
        }
    }
    return when (status) {
        Simkl.WATCHING -> "watching"
        Simkl.COMPLETED -> "completed"
        Simkl.ON_HOLD -> "hold"
        Simkl.NOT_INTERESTING -> "notinteresting"
        Simkl.PLAN_TO_WATCH -> "plantowatch"
        else -> throw NotImplementedError("Unknown status: $status")
    }
}

fun toTrackStatus(status: String) = when (status.lowercase()) {
    "watching" -> Simkl.WATCHING
    "completed" -> Simkl.COMPLETED
    "hold" -> Simkl.ON_HOLD
    "dropped", "notinteresting" -> Simkl.NOT_INTERESTING
    "plantowatch" -> Simkl.PLAN_TO_WATCH
    else -> Simkl.PLAN_TO_WATCH
}
// ANZ <--
