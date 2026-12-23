package io.github.movieboxtui.android.player

/**
 * Which way up the player is, YouTube style:
 *
 * * a video opens in portrait, even when the phone is held sideways;
 * * the full-screen button turns it to landscape and back, whatever the phone's own rotation
 *   setting says;
 * * once the phone is actually held the way the screen shows, turning the phone turns the video
 *   too, provided auto-rotate is on in the phone's settings.
 *
 * Pure logic; [PlayerActivity] feeds it the sensor angle and applies [hold].
 */
class PlayerOrientation(startInPortrait: Boolean = true) {
    enum class Hold { PORTRAIT, LANDSCAPE, FOLLOW_PHONE }

    var hold: Hold = if (startInPortrait) Hold.PORTRAIT else Hold.LANDSCAPE
        private set

    fun choose(landscape: Boolean): Hold {
        hold = if (landscape) Hold.LANDSCAPE else Hold.PORTRAIT
        return hold
    }

    /** Feeds the phone's angle in degrees (0 = upright). Returns true when [hold] changed. */
    fun onAngle(degrees: Int, autoRotate: Boolean): Boolean {
        val wanted = when (hold) {
            Hold.PORTRAIT -> Posture.UPRIGHT
            Hold.LANDSCAPE -> Posture.SIDEWAYS
            Hold.FOLLOW_PHONE -> return false
        }
        if (!autoRotate || postureOf(degrees) != wanted) return false
        hold = Hold.FOLLOW_PHONE
        return true
    }

    private enum class Posture { UPRIGHT, SIDEWAYS, BETWEEN }

    private fun postureOf(degrees: Int): Posture = when (degrees) {
        in 0..25, in 335..359 -> Posture.UPRIGHT
        in 65..115, in 245..295 -> Posture.SIDEWAYS
        else -> Posture.BETWEEN // includes "unknown" (-1), when the phone lies flat
    }
}
