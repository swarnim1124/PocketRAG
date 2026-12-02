package dev.pocketrag.data

import android.net.Uri
import kotlinx.coroutines.flow.StateFlow

interface PocketData {
    val settings: StateFlow<Settings>
    val history: History
    fun validate(settings: Settings): Settings
    fun save(settings: Settings)
    fun remote(settings: Settings = this.settings.value): Remote
    suspend fun upload(uri: Uri, api: Remote): Document
}
