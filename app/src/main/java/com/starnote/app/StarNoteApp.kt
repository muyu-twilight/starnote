package com.starnote.app

import android.app.Application
import com.starnote.app.data.NoteRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class StarNoteApp : Application() {
    lateinit var repository: NoteRepository
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        repository = NoteRepository(this)
        appScope.launch { repository.cleanupOrphans() }
    }
}
