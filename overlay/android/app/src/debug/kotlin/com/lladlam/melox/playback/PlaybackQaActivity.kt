package com.lladlam.melox.playback

import android.app.Activity
import android.os.Bundle

/** Gives the isolated test app a foreground window for Android's real audio focus policy. */
class PlaybackQaActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (packageName != "io.github.stdinin.melosnow.deviceqa") finish()
    }
}
