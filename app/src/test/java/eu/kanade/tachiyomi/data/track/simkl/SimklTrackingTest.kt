// ANZ -->
package eu.kanade.tachiyomi.data.track.simkl

import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklEpisode
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklRatingScore
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklSearchRatings
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklSearchResult
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklSearchResultIds
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklSyncItem
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklSyncResultIds
import eu.kanade.tachiyomi.data.track.simkl.dto.SimklSyncResultItem
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class SimklTrackingTest {

    @Test
    fun `detects media type from full and legacy Simkl tracking URLs`() {
        SimklMediaType.fromTrackingUrl("https://simkl.com/movies/54321") shouldBe SimklMediaType.MOVIE
        SimklMediaType.fromTrackingUrl("/movies/54321/inception") shouldBe SimklMediaType.MOVIE
        SimklMediaType.fromTrackingUrl("https://simkl.com/tv/12345") shouldBe SimklMediaType.TV
        SimklMediaType.fromTrackingUrl("/tv/12345/breaking-bad") shouldBe SimklMediaType.TV
        SimklMediaType.fromTrackingUrl("https://simkl.com/anime/38636") shouldBe SimklMediaType.ANIME
        SimklMediaType.fromTrackingUrl("/anime/38636/one-piece") shouldBe SimklMediaType.ANIME
    }

    @Test
    fun `maps Simkl search results accurately for Movie TV Show and Anime`() {
        val movie = SimklSearchResult(
            ids = SimklSearchResultIds(simklId = 54321L),
            title = "Inception",
            poster = "12/inception",
            overview = "A thief enters dreams.",
            year = 2010,
            ratings = SimklSearchRatings(simkl = SimklRatingScore(rating = 8.8)),
        ).toTrackSearch(SimklMediaType.MOVIE)

        movie.remote_id shouldBe 54321L
        movie.title shouldBe "Inception"
        movie.publishing_type shouldBe "Movie"
        movie.tracking_url shouldBe "https://simkl.com/movies/54321"
        movie.cover_url shouldBe "https://simkl.in/posters/12/inception_m.jpg"
        movie.total_episodes shouldBe 1L
        movie.start_date shouldBe "2010"
        movie.summary shouldBe "A thief enters dreams."
        movie.score shouldBe 8.8

        val tvShow = SimklSearchResult(
            ids = SimklSearchResultIds(simklId = 12345L),
            title = "Breaking Bad",
            epCount = 62L,
            poster = "34/breaking",
            overview = "A chemistry teacher turns to crime.",
            status = "ended",
            year = 2008,
        ).toTrackSearch(SimklMediaType.TV)

        tvShow.publishing_type shouldBe "TV Show"
        tvShow.tracking_url shouldBe "https://simkl.com/tv/12345"
        tvShow.cover_url shouldBe "https://simkl.in/posters/34/breaking_m.jpg"
        tvShow.total_episodes shouldBe 62L
        tvShow.start_date shouldBe "2008"

        val anime = SimklSearchResult(
            ids = SimklSearchResultIds(simklId = 38636L),
            titleRomaji = "One Piece",
            title = "One Piece",
            epCount = 1100L,
            poster = "56/onepiece",
            allTitles = listOf("One Piece", "ワンピース"),
            status = "airing",
            year = 1999,
        ).toTrackSearch(SimklMediaType.ANIME)

        anime.publishing_type shouldBe "Anime"
        anime.tracking_url shouldBe "https://simkl.com/anime/38636"
        anime.cover_url shouldBe "https://simkl.in/posters/56/onepiece_m.jpg"
        anime.total_episodes shouldBe 1100L
        anime.summary shouldBe "All titles:\nOne Piece\nワンピース"
    }

    @Test
    fun `merges and deduplicates multi-type search results by simkl ID with relevance ranking`() {
        val animeOnePiece = SimklSearchResult(
            ids = SimklSearchResultIds(simklId = 100L),
            title = "One Piece",
        ).toTrackSearch(SimklMediaType.ANIME)
        val duplicateTvOnePiece = SimklSearchResult(
            ids = SimklSearchResultIds(simklId = 100L),
            title = "One Piece",
        ).toTrackSearch(SimklMediaType.TV)
        val liveActionTv = SimklSearchResult(
            ids = SimklSearchResultIds(simklId = 200L),
            title = "One Piece",
        ).toTrackSearch(SimklMediaType.TV)
        val movieInception = SimklSearchResult(
            ids = SimklSearchResultIds(simklId = 300L),
            title = "Inception",
        ).toTrackSearch(SimklMediaType.MOVIE)

        val merged = SimklApi.mergeSearchResults(
            query = "Inception",
            animeResults = listOf(animeOnePiece),
            tvResults = listOf(duplicateTvOnePiece, liveActionTv),
            movieResults = listOf(movieInception),
        )

        merged.map { it.remote_id } shouldContainExactly listOf(300L, 100L, 200L)
        // Shared ID 100L retains Anime label rather than being overwritten by TV duplicate
        merged.first { it.remote_id == 100L }.publishing_type shouldBe "Anime"
    }

    @Test
    fun `maps linear episode count accurately across multiple TV seasons and ignores specials`() {
        val episodes = listOf(
            // Specials should be ignored
            SimklEpisode(season = 0, episode = 1, type = "special"),
            SimklEpisode(season = 1, episode = 99, type = "special"),
            // Season 1: 7 episodes
            *(1..7).map { SimklEpisode(season = 1, episode = it, type = "episode") }.toTypedArray(),
            // Season 2: 13 episodes
            *(1..13).map { SimklEpisode(season = 2, episode = it, type = "episode") }.toTypedArray(),
            // Season 3: 13 episodes
            *(1..13).map { SimklEpisode(season = 3, episode = it, type = "episode") }.toTypedArray(),
        )

        // Episode 10 -> all 7 of S1 + 3 of S2
        val ep10 = mapLinearEpisodeCountToSeasons(episodes, 10)
        ep10 shouldContainExactly listOf(
            SimklSeasonEpisodes(1, (1..7).toList()),
            SimklSeasonEpisodes(2, listOf(1, 2, 3)),
        )

        // Episode 22 -> all 7 of S1 + all 13 of S2 + 2 of S3
        val ep22 = mapLinearEpisodeCountToSeasons(episodes, 22)
        ep22 shouldContainExactly listOf(
            SimklSeasonEpisodes(1, (1..7).toList()),
            SimklSeasonEpisodes(2, (1..13).toList()),
            SimklSeasonEpisodes(3, listOf(1, 2)),
        )

        // Zero episodes watched -> empty list
        mapLinearEpisodeCountToSeasons(episodes, 0) shouldContainExactly emptyList()

        // All regular season numbers collected for history/remove
        collectSeasonNumbers(episodes, ep10) shouldContainExactly listOf(1, 2, 3)
    }

    @Test
    fun `falls back to season 1 when TV episode metadata is empty`() {
        val mapped = mapLinearEpisodeCountToSeasons(emptyList(), 5)
        mapped shouldContainExactly listOf(
            SimklSeasonEpisodes(1, listOf(1, 2, 3, 4, 5)),
        )
    }

    @Test
    fun `maps movie statuses safely to Simkl supported movie watchlists`() {
        val track = Track.create(TrackerManager.SIMKL).apply {
            remote_id = 54321L
            tracking_url = SimklMediaType.MOVIE.trackingUrl(54321L)
        }

        track.status = Simkl.COMPLETED
        track.toSimklStatus(SimklMediaType.MOVIE) shouldBe "completed"

        track.status = Simkl.WATCHING
        track.toSimklStatus(SimklMediaType.MOVIE) shouldBe "plantowatch"

        track.status = Simkl.ON_HOLD
        track.toSimklStatus(SimklMediaType.MOVIE) shouldBe "plantowatch"

        track.status = Simkl.NOT_INTERESTING
        track.toSimklStatus(SimklMediaType.MOVIE) shouldBe "notinteresting"

        val movieSyncItem = SimklSyncItem(
            movie = SimklSyncResultItem(
                title = "Inception",
                ids = SimklSyncResultIds(simkl = 54321L),
            ),
            status = "completed",
            userRating = 9,
        )
        val parsed = movieSyncItem.toAnimeTrack(SimklMediaType.MOVIE)!!
        parsed.total_episodes shouldBe 1L
        parsed.last_episode_seen shouldBe 1.0
        parsed.score shouldBe 9.0
        parsed.status shouldBe Simkl.COMPLETED
        parsed.tracking_url shouldBe "https://simkl.com/movies/54321"
    }
}
// ANZ <--
