package com.starnote.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.starnote.app.data.NoteRepository
import com.starnote.app.ui.EditorScreen
import com.starnote.app.ui.EditorViewModel
import com.starnote.app.ui.HomeScreen
import com.starnote.app.ui.HomeViewModel
import com.starnote.app.ui.TrashScreen
import com.starnote.app.ui.theme.StarNoteTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = (application as StarNoteApp).repository
        setContent {
            StarNoteTheme {
                StarNoteRoot(repository)
            }
        }
    }
}

private sealed interface Screen {
    data object Home : Screen
    data object Trash : Screen
    data class Editor(val noteId: String?, val session: Long) : Screen
}

private class EditorStoreOwner : ViewModelStoreOwner {
    override val viewModelStore: ViewModelStore = ViewModelStore()
}

@Composable
private fun StarNoteRoot(repo: NoteRepository) {
    val homeVm: HomeViewModel = viewModel(
        factory = viewModelFactory { initializer { HomeViewModel(repo) } },
    )
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var sessionCounter by remember { mutableLongStateOf(0L) }

    when (val current = screen) {
        Screen.Home -> {
            HomeScreen(
                vm = homeVm,
                onOpenNote = { id ->
                    sessionCounter += 1
                    screen = Screen.Editor(id, sessionCounter)
                },
                onNewNote = {
                    sessionCounter += 1
                    screen = Screen.Editor(null, sessionCounter)
                },
                onOpenTrash = { screen = Screen.Trash },
            )
        }

        Screen.Trash -> {
            BackHandler { screen = Screen.Home }
            TrashScreen(
                vm = homeVm,
                onBack = { screen = Screen.Home },
            )
        }

        is Screen.Editor -> {
            // 每次进入编辑页使用独立的 ViewModelStore，离开即清理，避免旧草稿/旧状态串页。
            val owner = remember(current.session) { EditorStoreOwner() }
            DisposableEffect(owner) {
                onDispose { owner.viewModelStore.clear() }
            }
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                val editorVm: EditorViewModel = viewModel(
                    key = "editor-${current.session}",
                    factory = viewModelFactory {
                        initializer { EditorViewModel(repo, current.noteId) }
                    },
                )
                EditorScreen(
                    vm = editorVm,
                    repo = repo,
                    onExit = { screen = Screen.Home },
                )
            }
        }
    }
}
