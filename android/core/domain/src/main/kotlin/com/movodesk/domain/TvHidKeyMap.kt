package com.movodesk.domain

/**
 * Pure JVM mapping from MovoDesk TV Remote actions to standard USB-HID
 * Keyboard (Page 0x07) and Consumer Control (Page 0x0C) usage codes.
 */
object TvHidKeyMap {
    const val CONSUMER_PLAY_PAUSE = 0x00CD
    const val CONSUMER_FAST_FORWARD = 0x00B3
    const val CONSUMER_REWIND = 0x00B4
    const val CONSUMER_NEXT_TRACK = 0x00B5
    const val CONSUMER_PREV_TRACK = 0x00B6
    const val CONSUMER_MUTE = 0x00E2
    const val CONSUMER_VOLUME_UP = 0x00E9
    const val CONSUMER_VOLUME_DOWN = 0x00EA
    const val CONSUMER_AC_SEARCH = 0x0221
    const val CONSUMER_AC_HOME = 0x0223
    const val CONSUMER_AC_BACK = 0x0224

    sealed class HidAction {
        data class Keyboard(val usageCode: Int) : HidAction()
        data class Consumer(val usage16: Int) : HidAction()
    }

    fun resolve(name: String): HidAction? = when (name) {
        "Up" -> HidAction.Keyboard(0x52)
        "Down" -> HidAction.Keyboard(0x51)
        "Left" -> HidAction.Keyboard(0x50)
        "Right" -> HidAction.Keyboard(0x4F)
        "Enter" -> HidAction.Keyboard(0x28)
        "Escape" -> HidAction.Keyboard(0x29)
        "Menu" -> HidAction.Keyboard(0x76)
        "PageUp" -> HidAction.Keyboard(0x4B)
        "PageDown" -> HidAction.Keyboard(0x4E)
        "Backspace" -> HidAction.Keyboard(0x2A)
        "D0" -> HidAction.Keyboard(0x27)
        "D1" -> HidAction.Keyboard(0x1E)
        "D2" -> HidAction.Keyboard(0x1F)
        "D3" -> HidAction.Keyboard(0x20)
        "D4" -> HidAction.Keyboard(0x21)
        "D5" -> HidAction.Keyboard(0x22)
        "D6" -> HidAction.Keyboard(0x23)
        "D7" -> HidAction.Keyboard(0x24)
        "D8" -> HidAction.Keyboard(0x25)
        "D9" -> HidAction.Keyboard(0x26)
        "Home" -> HidAction.Consumer(CONSUMER_AC_HOME)
        "Back" -> HidAction.Consumer(CONSUMER_AC_BACK)
        "Voice", "Search" -> HidAction.Consumer(CONSUMER_AC_SEARCH)
        "vol_up" -> HidAction.Consumer(CONSUMER_VOLUME_UP)
        "vol_down" -> HidAction.Consumer(CONSUMER_VOLUME_DOWN)
        "mute" -> HidAction.Consumer(CONSUMER_MUTE)
        "play_pause" -> HidAction.Consumer(CONSUMER_PLAY_PAUSE)
        "next" -> HidAction.Consumer(CONSUMER_NEXT_TRACK)
        "prev" -> HidAction.Consumer(CONSUMER_PREV_TRACK)
        "rewind" -> HidAction.Consumer(CONSUMER_REWIND)
        "fast_forward" -> HidAction.Consumer(CONSUMER_FAST_FORWARD)
        else -> null
    }
}
