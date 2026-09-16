package com.v1b3.hrsl.core.player

/**
 * Unified Device Video Capabilities accessor delegating to DeviceHardwareProfile.
 */
object DeviceVideoCapabilities {
    fun init() {
        DeviceHardwareProfile.init()
    }

    val maxHevcWidth: Int get() = DeviceHardwareProfile.maxHevcWidth
    val maxHevcHeight: Int get() = DeviceHardwareProfile.maxHevcHeight
    val maxAvcWidth: Int get() = DeviceHardwareProfile.maxAvcWidth
    val maxAvcHeight: Int get() = DeviceHardwareProfile.maxAvcHeight
    val supports4kHardware: Boolean get() = DeviceHardwareProfile.supports4kHardware
    val supportsDolbyVision: Boolean get() = DeviceHardwareProfile.supportsDolbyVisionHardware
}
