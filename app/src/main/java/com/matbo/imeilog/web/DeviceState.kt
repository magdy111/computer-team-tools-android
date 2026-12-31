package com.matbo.imeilog.web

/**
 * The part of the device state that is a decision rather than a reading: what the camera note means.
 *
 * Kept free of Android on purpose, so it is proved on the JVM with a unit test instead of on a
 * phone. The reads themselves stay in the shell, where they belong.
 */
object DeviceState {

    const val CAMERA_RESOLVES = "resolves"
    const val CAMERA_FILTERED = "filtered"
    const val CAMERA_NO_CAMERA = "no-camera"
    const val CAMERA_MISSING = "missing"

    /**
     * Why the capture intent did not resolve.
     *
     * The manifest declares <queries> for IMAGE_CAPTURE, so on Android 11 (API 30) and up a camera
     * app is normally visible and resolveActivity answers honestly. If it still comes back null on a
     * phone that does have a camera, that is package visibility, not absence: "filtered", never
     * "this phone has no camera app". Only a device that reports no camera hardware may be called
     * camera-less.
     */
    fun cameraNote(hasCamera: Boolean, resolves: Boolean, sdk: Int): String = when {
        !hasCamera -> CAMERA_NO_CAMERA
        resolves -> CAMERA_RESOLVES
        sdk >= 30 -> CAMERA_FILTERED
        else -> CAMERA_MISSING
    }
}
