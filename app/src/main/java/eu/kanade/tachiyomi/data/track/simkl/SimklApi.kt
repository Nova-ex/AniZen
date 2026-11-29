package eu.kanade.tachiyomi.data.track.simkl

import android.net.Uri
import androidx.core.net.toUri
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklEpisode
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklOAuth
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklSearchResult
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklShowDetails
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklSyncResult
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklSyncWatched
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklUser
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.jsonMime
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.lang.withIOContext
import uy.kohesive.injekt.injectLazy
import java.util.concurrent.ConcurrentHashMap

class SimklApi(private val client: OkHttpClient, interceptor: SimklInterceptor) {

    private val json: Json by injectLazy()

    private val authClient = client.newBuilder().addInterceptor(interceptor).build()

    // ANZ -->
    private val tvEpisodesCache = ConcurrentHashMap<Long, List<SimklEpisode>>()

    private val publicHeaders: Headers by lazy {
        Headers.Builder()
            .add("simkl-api-key", CLIENT_ID)
            .add("User-Agent", "AniZen v${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})")
            .build()
    }

    suspend fun addLibAnime(track: Track): Track {
        return withIOContext {
            val mediaType = SimklMediaType.fromTrackingUrl(track.tracking_url)
            addToList(track, mediaType)

            track
        }
    }

    private suspend fun addToList(track: Track, mediaType: SimklMediaType) {
        val payload = buildJsonObject {
            putJsonArray(mediaType.syncListKey) {
                addJsonObject {
                    putJsonObject("ids") {
                        put("simkl", track.remote_id)
                    }
                    put("to", track.toSimklStatus(mediaType))
                }
            }
        }.toString().toRequestBody(jsonMime)
        authClient.newCall(
            POST("$API_URL/sync/add-to-list", body = payload),
        ).awaitSuccess()
    }

    private suspend fun updateRating(track: Track, mediaType: SimklMediaType) {
        if (track.score <= 0.0) {
            val removePayload = buildJsonObject {
                putJsonArray(mediaType.syncListKey) {
                    addJsonObject {
                        putJsonObject("ids") {
                            put("simkl", track.remote_id)
                        }
                    }
                }
            }.toString().toRequestBody(jsonMime)
            authClient.newCall(
                POST("$API_URL/sync/ratings/remove", body = removePayload),
            ).awaitSuccess()
        } else {
            val ratePayload = buildJsonObject {
                putJsonArray(mediaType.syncListKey) {
                    addJsonObject {
                        putJsonObject("ids") {
                            put("simkl", track.remote_id)
                        }
                        put("rating", track.score.toInt())
                    }
                }
            }.toString().toRequestBody(jsonMime)
            authClient.newCall(
                POST("$API_URL/sync/ratings", body = ratePayload),
            ).awaitSuccess()
        }
    }

    private suspend fun updateMovieHistory(track: Track, watched: Boolean) {
        val payload = buildJsonObject {
            putJsonArray("movies") {
                addJsonObject {
                    putJsonObject("ids") {
                        put("simkl", track.remote_id)
                    }
                }
            }
        }.toString().toRequestBody(jsonMime)

        val endpoint = if (watched) "$API_URL/sync/history" else "$API_URL/sync/history/remove"
        authClient.newCall(
            POST(endpoint, body = payload),
        ).awaitSuccess()
    }

    private suspend fun updateShowProgress(track: Track, mediaType: SimklMediaType) {
        val watchedCount = track.last_episode_seen.toInt().coerceAtLeast(0)

        if (mediaType == SimklMediaType.TV) {
            val episodes = getTvEpisodes(track.remote_id)
            val mappedSeasons = mapLinearEpisodeCountToSeasons(episodes, watchedCount)
            val seasonsToRemove = collectSeasonNumbers(episodes, mappedSeasons)

            authClient.newCall(
                POST(
                    "$API_URL/sync/history/remove",
                    body = buildRemoveSeasonsPayload(track.remote_id, seasonsToRemove),
                ),
            ).awaitSuccess()

            if (mappedSeasons.isNotEmpty()) {
                authClient.newCall(
                    POST(
                        "$API_URL/sync/history",
                        body = buildSeasonsProgressPayload(track.remote_id, mappedSeasons),
                    ),
                ).awaitSuccess()
            }
        } else {
            // Anime uses single-season AniDB-style numbering
            authClient.newCall(
                POST(
                    "$API_URL/sync/history/remove",
                    body = buildRemoveSeasonsPayload(track.remote_id, listOf(1)),
                ),
            ).awaitSuccess()

            if (watchedCount > 0) {
                val animeSeason = listOf(
                    SimklSeasonEpisodes(
                        seasonNumber = 1,
                        episodeNumbers = (1..watchedCount).toList(),
                    ),
                )
                authClient.newCall(
                    POST(
                        "$API_URL/sync/history",
                        body = buildSeasonsProgressPayload(track.remote_id, animeSeason),
                    ),
                ).awaitSuccess()
            }
        }
    }

    private fun buildRemoveSeasonsPayload(simklId: Long, seasonNumbers: List<Int>): RequestBody =
        buildJsonObject {
            putJsonArray("shows") {
                addJsonObject {
                    putJsonObject("ids") {
                        put("simkl", simklId)
                    }
                    putJsonArray("seasons") {
                        for (seasonNum in seasonNumbers) {
                            addJsonObject {
                                put("number", seasonNum)
                            }
                        }
                    }
                }
            }
        }.toString().toRequestBody(jsonMime)

    private fun buildSeasonsProgressPayload(
        simklId: Long,
        seasons: List<SimklSeasonEpisodes>,
    ): RequestBody = buildJsonObject {
        putJsonArray("shows") {
            addJsonObject {
                putJsonObject("ids") {
                    put("simkl", simklId)
                }
                putJsonArray("seasons") {
                    for (season in seasons) {
                        addJsonObject {
                            put("number", season.seasonNumber)
                            putJsonArray("episodes") {
                                for (epNum in season.episodeNumbers) {
                                    addJsonObject {
                                        put("number", epNum)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }.toString().toRequestBody(jsonMime)

    suspend fun updateLibAnime(track: Track): Track {
        return withIOContext {
            val mediaType = SimklMediaType.fromTrackingUrl(track.tracking_url)
            if (mediaType == SimklMediaType.MOVIE) {
                val isCompleted = track.status == Simkl.COMPLETED || track.last_episode_seen >= 1.0
                updateMovieHistory(track, watched = isCompleted)
                addToList(track, mediaType)
                updateRating(track, mediaType)
            } else {
                updateShowProgress(track, mediaType)
                addToList(track, mediaType)
                updateRating(track, mediaType)
            }

            track
        }
    }

    suspend fun search(query: String): List<TrackSearch> {
        return withIOContext {
            coroutineScope {
                val animeDeferred = async { runCatching { searchByType(query, SimklMediaType.ANIME) } }
                val tvDeferred = async { runCatching { searchByType(query, SimklMediaType.TV) } }
                val movieDeferred = async { runCatching { searchByType(query, SimklMediaType.MOVIE) } }

                val animeResult = animeDeferred.await()
                val tvResult = tvDeferred.await()
                val movieResult = movieDeferred.await()

                if (animeResult.isFailure && tvResult.isFailure && movieResult.isFailure) {
                    throw animeResult.exceptionOrNull()
                        ?: tvResult.exceptionOrNull()
                        ?: movieResult.exceptionOrNull()!!
                }

                mergeSearchResults(
                    query = query,
                    animeResults = animeResult.getOrDefault(emptyList()),
                    tvResults = tvResult.getOrDefault(emptyList()),
                    movieResults = movieResult.getOrDefault(emptyList()),
                )
            }
        }
    }

    suspend fun searchByType(search: String, mediaType: SimklMediaType): List<TrackSearch> {
        return withIOContext {
            val searchUrl = "$API_URL/search/${mediaType.searchEndpoint}".toUri().buildUpon()
                .appendQueryParameter("q", search)
                .appendQueryParameter("extended", "full")
                .appendQueryParameter("client_id", CLIENT_ID)
                .build()
            with(json) {
                client.newCall(GET(searchUrl.toString(), headers = publicHeaders))
                    .awaitSuccess()
                    .parseAs<List<SimklSearchResult>>()
                    .map { it.toTrackSearch(mediaType) }
            }
        }
    }

    suspend fun getShowDetails(simklId: Long): SimklShowDetails? {
        return withIOContext {
            runCatching {
                val detailsUrl = "$API_URL/tv/$simklId".toUri().buildUpon()
                    .appendQueryParameter("extended", "full")
                    .appendQueryParameter("client_id", CLIENT_ID)
                    .build()
                with(json) {
                    client.newCall(GET(detailsUrl.toString(), headers = publicHeaders))
                        .awaitSuccess()
                        .parseAs<SimklShowDetails>()
                }
            }.getOrNull()
        }
    }

    suspend fun getTvEpisodes(simklId: Long): List<SimklEpisode> {
        tvEpisodesCache[simklId]?.let { return it }
        return withIOContext {
            val episodes = runCatching {
                val episodesUrl = "$API_URL/tv/episodes/$simklId".toUri().buildUpon()
                    .appendQueryParameter("extended", "full")
                    .appendQueryParameter("client_id", CLIENT_ID)
                    .build()
                with(json) {
                    client.newCall(GET(episodesUrl.toString(), headers = publicHeaders))
                        .awaitSuccess()
                        .parseAs<List<SimklEpisode>>()
                }
            }.getOrDefault(emptyList())
            if (episodes.isNotEmpty()) {
                tvEpisodesCache[simklId] = episodes
            }
            episodes
        }
    }
    // ANZ <--

    suspend fun getAllItems(): SimklSyncResult {
        return withIOContext {
            with(json) {
                authClient.newCall(GET("$API_URL/sync/all-items"))
                    .awaitSuccess()
                    .parseAs<SimklSyncResult>()
            }
        }
    }

    /**
     * Checks if the given [track] exists in the user's list and
     * returns all info about it or null if it isn't found.
     */
    suspend fun findLibAnime(track: Track): Track? {
        return withIOContext {
            // ANZ -->
            val mediaType = SimklMediaType.fromTrackingUrl(track.tracking_url)
            val directItems = runCatching {
                val url = "$API_URL/sync/all-items/${mediaType.allItemsEndpoint}/"
                with(json) {
                    authClient.newCall(GET(url))
                        .awaitSuccess()
                        .parseAs<SimklSyncResult?>()
                        ?.getFromMediaType(mediaType)
                }
            }

            if (directItems.isSuccess) {
                val matched = directItems.getOrNull()?.firstOrNull { item ->
                    item.getMediaObject(mediaType)?.ids?.simkl == track.remote_id
                }
                return@withIOContext matched?.toAnimeTrack(mediaType)
            }

            // Fallback when /sync/all-items/{type}/ fails (e.g. 400 max_items):
            // probe /sync/watched to narrow down to the item's specific status bucket.
            val payload = buildJsonArray {
                addJsonObject {
                    put("simkl", track.remote_id)
                }
            }.toString().toRequestBody(jsonMime)
            val foundAnime = with(json) {
                authClient.newCall(
                    POST("$API_URL/sync/watched", body = payload),
                )
                    .awaitSuccess()
                    .parseAs<List<SimklSyncWatched>>()
                    .firstOrNull() ?: return@withIOContext null
            }

            if (foundAnime.result != true) return@withIOContext null
            val status = foundAnime.list ?: return@withIOContext null
            val statusUrl = "$API_URL/sync/all-items/${mediaType.allItemsEndpoint}/$status"
            val matched = with(json) {
                authClient.newCall(GET(statusUrl))
                    .awaitSuccess()
                    .parseAs<SimklSyncResult?>()
                    ?.getFromMediaType(mediaType)
                    ?.firstOrNull { item ->
                        item.getMediaObject(mediaType)?.ids?.simkl == track.remote_id
                    } ?: return@withIOContext null
            }

            matched.toAnimeTrack(mediaType, fallbackStatus = status)
            // ANZ <--
        }
    }

    // ANZ -->
    suspend fun getCurrentUser(): Int {
        return withIOContext {
            with(json) {
                authClient.newCall(GET("$API_URL/users/settings"))
                    .awaitSuccess()
                    .parseAs<SimklUser>()
                    .account.id
            }
        }
    }
    // ANZ <--

    suspend fun accessToken(code: String): SimklOAuth {
        return withIOContext {
            with(json) {
                client.newCall(accessTokenRequest(code))
                    .awaitSuccess()
                    .parseAs()
            }
        }
    }

    private fun accessTokenRequest(code: String) = POST(
        OAUTH_URL,
        body = buildJsonObject {
            put("code", code)
            put("client_id", CLIENT_ID)
            put("client_secret", CLIENT_SECRET)
            put("redirect_uri", REDIRECT_URL)
            put("grant_type", "authorization_code")
        }.toString().toRequestBody(jsonMime),
    )

    companion object {
        const val CLIENT_ID = "4fa5154798aebc0a5af65a38edd40775026811ef8564c0275d1498526f40ec33"
        private const val CLIENT_SECRET = "94fa816f1a0af6841e38923cc89415d1e43194e4b731d97992127c83ebe2bd09"

        private const val BASE_URL = "https://simkl.com"
        private const val API_URL = "https://api.simkl.com"
        private const val OAUTH_URL = "$API_URL/oauth/token"
        private const val LOGIN_URL = "$BASE_URL/oauth/authorize"
        const val POSTERS_URL = "https://simkl.in/posters/"

        private const val REDIRECT_URL = "anizen://simkl-auth"

        fun authUrl(): Uri =
            LOGIN_URL.toUri().buildUpon()
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("client_id", CLIENT_ID)
                .appendQueryParameter("redirect_uri", REDIRECT_URL)
                .build()

        // ANZ -->
        internal fun mergeSearchResults(
            query: String,
            animeResults: List<TrackSearch>,
            tvResults: List<TrackSearch>,
            movieResults: List<TrackSearch>,
        ): List<TrackSearch> {
            data class RankedResult(
                val track: TrackSearch,
                val rankIndex: Int,
                val typePriority: Int,
            )

            val deduplicated = linkedMapOf<Long, RankedResult>()
            val buckets = listOf(
                animeResults to 0,
                tvResults to 1,
                movieResults to 2,
            )

            for ((list, priority) in buckets) {
                list.forEachIndexed { index, item ->
                    val existing = deduplicated[item.remote_id]
                    if (existing == null) {
                        deduplicated[item.remote_id] = RankedResult(item, index, priority)
                    } else if (index < existing.rankIndex) {
                        // Keep higher-priority media classification (e.g. Anime over TV),
                        // while adopting the better relevance rank.
                        deduplicated[item.remote_id] = existing.copy(rankIndex = index)
                    }
                }
            }

            val normalizedQuery = query.trim().lowercase()
            return deduplicated.values
                .sortedWith(
                    compareBy<RankedResult> { entry ->
                        val title = entry.track.title.trim().lowercase()
                        when {
                            normalizedQuery.isNotEmpty() && title == normalizedQuery -> 0
                            normalizedQuery.isNotEmpty() && title.startsWith(normalizedQuery) -> 1
                            else -> 2
                        }
                    }
                        .thenBy { it.rankIndex }
                        .thenBy { it.typePriority },
                )
                .map { it.track }
        }
        // ANZ <--
    }
}
