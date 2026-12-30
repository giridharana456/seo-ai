// Copyright 2026 SEO AI contributors. SPDX-License-Identifier: Apache-2.0

package gg.seoai.control

import android.app.Application
import android.content.Context
import gg.seoai.control.voice.VoiceController

class SeoApp : Application() {
    lateinit var prefs: AppPrefs
        private set

    val controller: VoiceController by lazy { VoiceController(this) }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
    }
}

val Context.seo: SeoApp get() = applicationContext as SeoApp
