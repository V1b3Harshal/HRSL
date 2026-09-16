package com.v1b3.hrsl.ui.player

import android.content.Context
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import com.v1b3.hrsl.core.player.DeviceHardwareProfile
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory

@OptIn(UnstableApi::class)
class FixedNextRenderersFactory(context: Context) : NextRenderersFactory(context) {

    init {
        // 1. Enable automatic decoder fallback to secondary/software decoders if primary fails
        setEnableDecoderFallback(true)

        // 2. Map Dolby Vision (dvhe/dvh1) to standard HEVC when no dedicated Dolby Vision decoder exists
        setMediaCodecSelector(object : MediaCodecSelector {
            override fun getDecoderInfos(
                mimeType: String,
                requiresSecureDecoder: Boolean,
                requiresTunnelingDecoder: Boolean
            ): List<MediaCodecInfo> {
                val standardDecoders = MediaCodecSelector.DEFAULT.getDecoderInfos(
                    mimeType,
                    requiresSecureDecoder,
                    requiresTunnelingDecoder
                )
                if (mimeType.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true)) {
                    if (DeviceHardwareProfile.supportsDolbyVisionProfile8 && standardDecoders.isNotEmpty()) {
                        return standardDecoders
                    }
                    val hevcDecoders = MediaCodecSelector.DEFAULT.getDecoderInfos(
                        MimeTypes.VIDEO_H265,
                        requiresSecureDecoder,
                        requiresTunnelingDecoder
                    )
                    val combined = ArrayList(standardDecoders)
                    for (dec in hevcDecoders) {
                        if (combined.none { it.name == dec.name }) {
                            combined.add(dec)
                        }
                    }
                    return combined
                }
                return standardDecoders
            }
        })
    }

    override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
        val baseFactory = super.getCodecAdapterFactory()
        return object : MediaCodecAdapter.Factory {
            override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
                val mediaFormat = configuration.mediaFormat
                val mime = mediaFormat.getString(MediaFormat.KEY_MIME)

                // If feeding Dolby Vision bitstream into an HEVC decoder (e.g. c2.qti.hevc.decoder):
                // Qualcomm / MediaTek HEVC decoders crash with 0x80000000 if KEY_MIME is video/dolby-vision
                val codecName = configuration.codecInfo.name
                if (mime?.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true) == true &&
                    codecName.contains("hevc", ignoreCase = true)) {
                    Log.i("FixedNextRenderers", "Sanitizing KEY_MIME from $mime to ${MediaFormat.MIMETYPE_VIDEO_HEVC} for $codecName")
                    mediaFormat.setString(MediaFormat.KEY_MIME, MediaFormat.MIMETYPE_VIDEO_HEVC)

                    if (mediaFormat.containsKey(MediaFormat.KEY_PROFILE)) {
                        val profile = mediaFormat.getInteger(MediaFormat.KEY_PROFILE)
                        // Profile 256 is DolbyVisionProfileDvheDtb (Profile 8)
                        if (profile >= 256 && !DeviceHardwareProfile.supportsDolbyVisionProfile8) {
                            val targetProfile = if (DeviceHardwareProfile.supportsHevcMain10) {
                                CodecProfileLevel.HEVCProfileMain10
                            } else {
                                CodecProfileLevel.HEVCProfileMain
                            }
                            Log.i("FixedNextRenderers", "Sanitizing Dolby Vision profile $profile -> $targetProfile for $codecName")
                            mediaFormat.setInteger(MediaFormat.KEY_PROFILE, targetProfile)
                        }
                    }
                }
                return baseFactory.createAdapter(configuration)
            }
        }
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>
    ) {
        val renderer = TextRenderer(output, outputLooper).apply {
            experimentalSetLegacyDecodingEnabled(true)
        }
        out.add(renderer)
    }
}
