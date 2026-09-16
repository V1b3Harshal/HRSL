package com.v1b3.hrsl.core.pipeline

import kotlinx.serialization.Serializable

@Serializable
data class PipelineStep(
    val id: String,
    val method: String = "GET",
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val isCaptchaCandidate: Boolean = false
)

@Serializable
data class PipelineExtraction(
    val stepId: String,
    val type: String, // "JSON_PATH" | "REGEX"
    val target: String,
    val outputType: String, // "STREAM_URL" | "AUTH_HEADER" | "NEXT_URL"
    val headerKey: String? = null
)

@Serializable
data class PipelineRecipe(
    val provider: String,
    val id: String,
    val steps: List<PipelineStep> = emptyList(),
    val extractions: List<PipelineExtraction> = emptyList(),
    val playbackHeaders: Map<String, String> = emptyMap()
)

@Serializable
data class EncryptedRecipeResponse(
    val encrypted: Boolean = false,
    val iv: String? = null,
    val payload: String? = null,
    val error: String? = null
)
