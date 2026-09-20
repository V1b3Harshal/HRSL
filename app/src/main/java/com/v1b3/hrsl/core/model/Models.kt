package com.v1b3.hrsl.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class MediaType {
    MOVIE, TV
}

@Serializable
data class MediaItem(
    val id: String,
    val title: String,
    val poster: String? = null,
    val banner: String? = null,
    val year: Int? = null,
    val type: MediaType = MediaType.MOVIE,
    val provider: String = "auracinema"
)

@Serializable
data class MediaDetails(
    val id: String,
    val title: String,
    val description: String? = null,
    val poster: String? = null,
    val banner: String? = null,
    val year: Int? = null,
    val type: MediaType = MediaType.MOVIE,
    val provider: String = "auracinema",
    val seasons: List<Season> = emptyList(),
    val episodes: List<Episode> = emptyList()
)

@Serializable
data class Season(
    val seasonNumber: Int,
    val title: String = "Season $seasonNumber"
)

@Serializable
data class Episode(
    val id: String,
    val episodeNumber: Int,
    val seasonNumber: Int = 1,
    val title: String? = "Episode $episodeNumber",
    val description: String? = null,
    val poster: String? = null,
    val data: String = id
)

@Serializable
data class StreamItem(
    val url: String,
    val name: String? = null,
    val quality: String? = null,
    val format: String = "M3U8",
    val headers: Map<String, String> = emptyMap(),
    val provider: String = ""
)
@Serializable
data class SubtitleTrackItem(
    val lang: String,
    val url: String,
    val headers: Map<String, String> = emptyMap()
)

sealed interface Resource<out T> {
    data object Loading : Resource<Nothing>
    data class Success<T>(val data: T) : Resource<T>
    data class Error(val message: String, val cause: Throwable? = null) : Resource<Nothing>
}
