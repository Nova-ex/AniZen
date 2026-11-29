package eu.kanade.tachiyomi.data.track.simkl

import android.graphics.Color
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.AnimeTracker
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.ImportStatusFilter
import eu.kanade.tachiyomi.data.track.ImportableEntry
import eu.kanade.tachiyomi.data.track.ImportableTracker
import eu.kanade.tachiyomi.data.track.TrackerTitleNormalizer
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.data.track.simkl.SimklApi.Companion.POSTERS_URL
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklOAuth
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import uy.kohesive.injekt.injectLazy
import tachiyomi.domain.track.model.Track as DomainAnimeTrack

class Simkl(id: Long) : BaseTracker(id, "Simkl"), AnimeTracker, ImportableTracker {

    companion object {
        const val WATCHING = 1L
        const val COMPLETED = 2L
        const val ON_HOLD = 3L
        const val NOT_INTERESTING = 4L
        const val PLAN_TO_WATCH = 5L

        private val SCORE_LIST = IntRange(0, 10)
            .map(Int::toString)
            .toImmutableList()
    }

    private val json: Json by injectLazy()

    private val interceptor by lazy { SimklInterceptor(this) }

    private val api by lazy { SimklApi(client, interceptor) }

    override fun getScoreList(): ImmutableList<String> = SCORE_LIST

    override fun displayScore(track: DomainAnimeTrack): String {
        return track.score.toInt().toString()
    }

    private suspend fun add(track: Track): Track {
        return api.addLibAnime(track)
    }

    override suspend fun update(track: Track, didWatchEpisode: Boolean): Track {
        // ANZ -->
        val mediaType = SimklMediaType.fromTrackingUrl(track.tracking_url)
        if (mediaType == SimklMediaType.MOVIE) {
            track.total_episodes = 1L
            when {
                didWatchEpisode -> {
                    track.status = COMPLETED
                    track.last_episode_seen = 1.0
                }
                track.status == COMPLETED -> {
                    track.last_episode_seen = 1.0
                }
                track.status == WATCHING && track.last_episode_seen >= 1.0 -> {
                    track.status = COMPLETED
                    track.last_episode_seen = 1.0
                }
                track.status == WATCHING || track.status == ON_HOLD -> {
                    track.status = PLAN_TO_WATCH
                    track.last_episode_seen = 0.0
                }
                else -> {
                    track.last_episode_seen = 0.0
                }
            }
        } else if (track.status != COMPLETED) {
            if (didWatchEpisode) {
                if (track.total_episodes > 0 && track.last_episode_seen.toLong() >= track.total_episodes) {
                    track.status = COMPLETED
                } else {
                    track.status = WATCHING
                }
            }
        }

        return api.updateLibAnime(track)
        // ANZ <--
    }

    override suspend fun bind(track: Track, hasSeenEpisodes: Boolean): Track {
        // ANZ -->
        val mediaType = SimklMediaType.fromTrackingUrl(track.tracking_url)
        track.tracking_url = mediaType.trackingUrl(track.remote_id)

        if (mediaType == SimklMediaType.MOVIE) {
            track.total_episodes = 1L
        } else if (mediaType == SimklMediaType.TV && track.total_episodes <= 0L) {
            api.getShowDetails(track.remote_id)?.totalEpisodes?.takeIf { it > 0L }?.let {
                track.total_episodes = it
            }
        }

        val remoteTrack = api.findLibAnime(track)
        return if (remoteTrack != null) {
            track.copyPersonalFrom(remoteTrack)
            track.library_id = remoteTrack.library_id

            if (mediaType == SimklMediaType.MOVIE) {
                track.total_episodes = 1L
                if (hasSeenEpisodes || track.status == COMPLETED) {
                    track.status = COMPLETED
                    track.last_episode_seen = 1.0
                }
            } else {
                if (remoteTrack.total_episodes > 0L) {
                    track.total_episodes = remoteTrack.total_episodes
                }
                if (track.status != COMPLETED && hasSeenEpisodes) {
                    track.status = if (track.total_episodes > 0L && track.last_episode_seen.toLong() >= track.total_episodes) {
                        COMPLETED
                    } else {
                        WATCHING
                    }
                }
            }

            update(track)
        } else {
            // Set default fields if it's not found in the list
            track.score = 0.0
            if (mediaType == SimklMediaType.MOVIE) {
                if (hasSeenEpisodes) {
                    track.status = COMPLETED
                    track.last_episode_seen = 1.0
                    update(track)
                } else {
                    track.status = PLAN_TO_WATCH
                    track.last_episode_seen = 0.0
                    add(track)
                }
            } else {
                track.status = if (hasSeenEpisodes) WATCHING else PLAN_TO_WATCH
                add(track)
            }
        }
        // ANZ <--
    }

    override suspend fun searchAnime(query: String): List<TrackSearch> {
        // ANZ -->
        val normalized = TrackerTitleNormalizer.normalizeForAutoMatch(query)
        val results = api.search(normalized)
        if (results.isNotEmpty() || normalized == query) {
            return results
        }
        return api.search(query)
        // ANZ <--
    }

    override suspend fun refresh(track: Track): Track {
        // ANZ -->
        val mediaType = SimklMediaType.fromTrackingUrl(track.tracking_url)
        track.tracking_url = mediaType.trackingUrl(track.remote_id)

        api.findLibAnime(track)?.let { remoteTrack ->
            track.copyPersonalFrom(remoteTrack)
            if (mediaType == SimklMediaType.MOVIE) {
                track.total_episodes = 1L
            } else if (remoteTrack.total_episodes > 0L) {
                track.total_episodes = remoteTrack.total_episodes
            }
        }

        if (mediaType == SimklMediaType.MOVIE) {
            track.total_episodes = 1L
        } else if (mediaType == SimklMediaType.TV && track.total_episodes <= 0L) {
            api.getShowDetails(track.remote_id)?.totalEpisodes?.takeIf { it > 0L }?.let {
                track.total_episodes = it
            }
        }
        return track
        // ANZ <--
    }

    override fun getLogo() = R.drawable.ic_tracker_simkl

    override fun getLogoColor() = Color.rgb(0, 0, 0)

    override fun getStatusListAnime(): List<Long> {
        return listOf(WATCHING, COMPLETED, ON_HOLD, NOT_INTERESTING, PLAN_TO_WATCH)
    }

    override fun getStatusForAnime(status: Long): StringResource? = when (status) {
        WATCHING -> MR.strings.watching
        PLAN_TO_WATCH -> MR.strings.plan_to_watch
        COMPLETED -> MR.strings.completed
        ON_HOLD -> MR.strings.on_hold
        NOT_INTERESTING -> MR.strings.not_interesting
        else -> null
    }

    override fun getWatchingStatus(): Long = WATCHING

    override fun getRewatchingStatus(): Long = 0

    override fun getCompletionStatus(): Long = COMPLETED

    override suspend fun login(username: String, password: String) = login(password)

    suspend fun login(code: String) {
        try {
            val oauth = api.accessToken(code)
            interceptor.newAuth(oauth)
            val user = api.getCurrentUser()
            saveCredentials(user.toString(), oauth.accessToken)
        } catch (e: Throwable) {
            // ANZ -->
            logcat(LogPriority.ERROR, e) { "Simkl OAuth login failed" }
            // ANZ <--
            logout()
        }
    }

    fun saveToken(oauth: SimklOAuth?) {
        trackPreferences.trackToken(this).set(json.encodeToString(oauth))
    }

    fun restoreToken(): SimklOAuth? {
        return try {
            json.decodeFromString<SimklOAuth>(trackPreferences.trackToken(this).get())
        } catch (e: Exception) {
            null
        }
    }

    override fun logout() {
        super.logout()
        trackPreferences.trackToken(this).delete()
        interceptor.newAuth(null)
    }

    override fun getNoticeStringRes(): StringResource {
        return MR.strings.simkl_import_notice
    }

    override suspend fun getImportableList(): List<ImportableEntry> {
        // ANZ -->
        val syncResult = api.getAllItems()
        val typedItems = buildList {
            syncResult.anime.orEmpty().forEach { add(it to SimklMediaType.ANIME) }
            syncResult.shows.orEmpty().forEach { add(it to SimklMediaType.TV) }
            syncResult.tv.orEmpty().forEach { add(it to SimklMediaType.TV) }
            syncResult.movies.orEmpty().forEach { add(it to SimklMediaType.MOVIE) }
        }.distinctBy { (item, mediaType) -> item.getMediaObject(mediaType)?.ids?.simkl }

        return typedItems.mapNotNull { (item, mediaType) ->
            val resultData = item.getMediaObject(mediaType) ?: return@mapNotNull null
            val isMovie = mediaType == SimklMediaType.MOVIE
            val statusStr = item.status ?: "watching"
            val mappedStatusFilter = when (statusStr) {
                "watching" -> ImportStatusFilter.WATCHING
                "plantowatch" -> ImportStatusFilter.PLAN_TO_WATCH
                "completed" -> ImportStatusFilter.COMPLETED
                "hold" -> ImportStatusFilter.ON_HOLD
                else -> null
            }
            val cover = resultData.poster?.takeIf { it.isNotBlank() }?.let { "$POSTERS_URL${it}_m.jpg" } ?: ""
            val totalEps = if (isMovie) 1L else (item.totalEpisodesCount ?: 0L)
            val epsSeen = if (isMovie) {
                if (statusStr == "completed") 1 else 0
            } else {
                item.watchedEpisodesCount?.toInt() ?: 0
            }

            ImportableEntry(
                remoteId = resultData.ids.simkl,
                title = resultData.title,
                coverUrl = cover,
                totalEpisodes = totalEps,
                episodesSeen = epsSeen,
                score = item.userRating?.toDouble() ?: 0.0,
                status = toTrackStatus(statusStr),
                statusFilter = mappedStatusFilter,
                startDate = 0L,
                finishDate = 0L,
                trackingUrl = mediaType.trackingUrl(resultData.ids.simkl),
            )
        }
        // ANZ <--
    }
}
