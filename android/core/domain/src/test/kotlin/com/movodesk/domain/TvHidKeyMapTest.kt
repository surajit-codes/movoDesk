package com.movodesk.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvHidKeyMapTest {
    @Test
    fun resolve_mapsConsumerControlCodesCorrectly() {
        assertEquals(TvHidKeyMap.HidAction.Consumer(0x0224), TvHidKeyMap.resolve("Back"))
        assertEquals(TvHidKeyMap.HidAction.Consumer(0x0223), TvHidKeyMap.resolve("Home"))
        assertEquals(TvHidKeyMap.HidAction.Consumer(0x0221), TvHidKeyMap.resolve("Voice"))
        assertEquals(TvHidKeyMap.HidAction.Consumer(0x00E9), TvHidKeyMap.resolve("vol_up"))
        assertEquals(TvHidKeyMap.HidAction.Consumer(0x00EA), TvHidKeyMap.resolve("vol_down"))
        assertEquals(TvHidKeyMap.HidAction.Consumer(0x00E2), TvHidKeyMap.resolve("mute"))
        assertEquals(TvHidKeyMap.HidAction.Consumer(0x00CD), TvHidKeyMap.resolve("play_pause"))
        assertEquals(TvHidKeyMap.HidAction.Consumer(0x00B4), TvHidKeyMap.resolve("rewind"))
        assertEquals(TvHidKeyMap.HidAction.Consumer(0x00B3), TvHidKeyMap.resolve("fast_forward"))
    }

    @Test
    fun resolve_mapsKeyboardNavigationAndDigitsCorrectly() {
        assertEquals(TvHidKeyMap.HidAction.Keyboard(0x52), TvHidKeyMap.resolve("Up"))
        assertEquals(TvHidKeyMap.HidAction.Keyboard(0x28), TvHidKeyMap.resolve("Enter"))
        assertEquals(TvHidKeyMap.HidAction.Keyboard(0x76), TvHidKeyMap.resolve("Menu"))
        assertEquals(TvHidKeyMap.HidAction.Keyboard(0x4B), TvHidKeyMap.resolve("PageUp"))
        assertEquals(TvHidKeyMap.HidAction.Keyboard(0x4E), TvHidKeyMap.resolve("PageDown"))
        assertEquals(TvHidKeyMap.HidAction.Keyboard(0x27), TvHidKeyMap.resolve("D0"))
        assertNull(TvHidKeyMap.resolve("unknown_action"))
    }
}
