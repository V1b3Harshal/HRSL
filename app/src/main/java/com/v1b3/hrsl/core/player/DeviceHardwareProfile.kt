package com.v1b3.hrsl.core.player

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log

/**
 * Pre-flight Device Hardware & Decoder Profiler.
 * Discovers device video capabilities on application boot to prevent decoder crashes,
 * frame drops, and unsupported profile errors before playback starts.
 */
object DeviceHardwareProfile {
    private const val TAG = "DeviceHardwareProfile"

    @Volatile
    var isInitialized: Boolean = false
        private set

    var supports4kHardware: Boolean = false
        private set
    var supportsDolbyVisionHardware: Boolean = false
        private set
    var supportsDolbyVisionProfile8: Boolean = false
        private set
    var supportsDolbyVisionProfile5: Boolean = false
        private set
    var supportsDolbyVisionProfile7: Boolean = false
        private set
    var supportsHevcMain10: Boolean = false
        private set
    var supportsAv1: Boolean = false
        private set
    var maxHevcWidth: Int = 1920
        private set
    var maxHevcHeight: Int = 1088
        private set
    var maxAvcWidth: Int = 1920
        private set
    var maxAvcHeight: Int = 1088
        private set
    var hardwareDecoderCount: Int = 0
        private set
    var preferredHevcDecoderName: String? = null
        private set

    fun init(context: Context? = null) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            try {
                val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                for (codec in codecList.codecInfos) {
                    if (codec.isEncoder) continue
                    val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        codec.isHardwareAccelerated
                    } else {
                        !codec.name.startsWith("OMX.google.", ignoreCase = true) &&
                        !codec.name.startsWith("c2.android.", ignoreCase = true)
                    }
                    if (isHw) hardwareDecoderCount++

                    for (type in codec.supportedTypes) {
                        val caps = try { codec.getCapabilitiesForType(type) } catch (_: Throwable) { null } ?: continue

                        // Check Dolby Vision
                        if (type.equals(MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION, ignoreCase = true) && isHw) {
                            supportsDolbyVisionHardware = true
                            caps.profileLevels?.forEach { pl ->
                                when (pl.profile) {
                                    CodecProfileLevel.DolbyVisionProfileDvheDtb -> supportsDolbyVisionProfile8 = true // 256
                                    CodecProfileLevel.DolbyVisionProfileDvheStn -> supportsDolbyVisionProfile5 = true // 32
                                    CodecProfileLevel.DolbyVisionProfileDvheDth -> supportsDolbyVisionProfile7 = true // 128
                                }
                            }
                        }

                        // Check HEVC
                        if (type.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)) {
                            if (isHw) {
                                if (preferredHevcDecoderName == null) {
                                    preferredHevcDecoderName = codec.name
                                }
                                caps.profileLevels?.forEach { pl ->
                                    if (pl.profile == CodecProfileLevel.HEVCProfileMain10 ||
                                        pl.profile == CodecProfileLevel.HEVCProfileMain10HDR10 ||
                                        pl.profile == CodecProfileLevel.HEVCProfileMain10HDR10Plus) {
                                        supportsHevcMain10 = true
                                    }
                                }
                            }
                            val videoCaps = caps.videoCapabilities
                            if (videoCaps != null && isHw) {
                                val w = videoCaps.supportedWidths.upper
                                val h = videoCaps.supportedHeights.upper
                                if (w > maxHevcWidth) maxHevcWidth = w
                                if (h > maxHevcHeight) maxHevcHeight = h
                                if (w >= 3840 && h >= 2160) {
                                    supports4kHardware = true
                                }
                            }
                        }

                        // Check AVC
                        if (type.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true)) {
                            val videoCaps = caps.videoCapabilities
                            if (videoCaps != null && isHw) {
                                val w = videoCaps.supportedWidths.upper
                                val h = videoCaps.supportedHeights.upper
                                if (w > maxAvcWidth) maxAvcWidth = w
                                if (h > maxAvcHeight) maxAvcHeight = h
                            }
                        }

                        // Check AV1
                        if (type.contains("av01", ignoreCase = true) || type.contains("av1", ignoreCase = true)) {
                            supportsAv1 = true
                        }
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Failed inspecting codecs", e)
            }
            isInitialized = true
            Log.i(TAG, "Pre-flight Hardware Assessment complete: 4K=$supports4kHardware, DV=$supportsDolbyVisionHardware (P8=$supportsDolbyVisionProfile8, P5=$supportsDolbyVisionProfile5), HEVC10=$supportsHevcMain10, AV1=$supportsAv1, Max=${maxHevcWidth}x${maxHevcHeight}, HWDecoders=$hardwareDecoderCount ($preferredHevcDecoderName)")
        }
    }

}
