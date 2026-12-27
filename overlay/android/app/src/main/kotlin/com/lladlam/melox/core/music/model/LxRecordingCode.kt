package com.lladlam.melox.core.music.model

import org.json.JSONObject
import java.util.Locale

internal fun lxRecordingCode(value: String?): String? = value?.trim()?.uppercase(Locale.ROOT)
    ?.replace("-", "")?.takeIf(TrackIsrc::isValid)

internal fun lxRecordingCode(row: JSONObject): String? =
    lxRecordingCode(row.opt("isrc") as? String) ?: lxRecordingCode(row.opt("ISRC") as? String)
