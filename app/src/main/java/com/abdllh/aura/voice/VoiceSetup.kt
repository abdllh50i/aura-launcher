package com.abdllh.aura.voice

/** The apps the assistant leans on. */
object VoiceSetup {
    /** The Google app: Android's speech recogniser (the unit's firmware has none; it comes from the Play Store). */
    const val GOOGLE_APP = "com.google.android.googlequicksearchbox"

    /** Speech Services by Google: a voice that speaks Arabic (the firmware has no text-to-speech engine at all). */
    const val GOOGLE_TTS = "com.google.android.tts"
}
