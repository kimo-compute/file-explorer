package com.offline.filemanager

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.offline.filemanager.permissions.PermissionScreen
import com.offline.filemanager.permissions.hasStoragePermission
import com.offline.filemanager.permissions.openStoragePermissionSettings
import com.offline.filemanager.ui.explorer.ExplorerScreen
import com.offline.filemanager.ui.explorer.ExplorerViewModel
import com.offline.filemanager.ui.search.SearchScreen
import com.offline.filemanager.ui.search.SearchViewModel
import com.offline.filemanager.ui.theme.FileManagerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            FileManagerTheme {
                var hasPermission by remember { mutableStateOf(hasStoragePermission()) }
                val lifecycleOwner = LocalLifecycleOwner.current

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            hasPermission = hasStoragePermission()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                val explorerViewModel: ExplorerViewModel = viewModel()
                val searchViewModel: SearchViewModel = viewModel()
                var showSearch by rememberSaveable { mutableStateOf(false) }

                // Handle permission revocation while the app is alive: cancel
                // work and reset to Internal Storage for the next grant.
                LaunchedEffect(hasPermission) {
                    if (!hasPermission) {
                        showSearch = false
                        explorerViewModel.onPermissionRevoked()
                    }
                }

                when {
                    !hasPermission -> {
                        PermissionScreen(
                            onRequestPermission = {
                                openStoragePermissionSettings(this@MainActivity)
                            },
                        )
                    }

                    showSearch -> {
                        SearchScreen(
                            viewModel = searchViewModel,
                            rootPath = explorerViewModel.rootPath,
                            onBack = { showSearch = false },
                            onResultSelected = { hit ->
                                explorerViewModel.openSearchHit(hit)
                                showSearch = false
                            },
                        )
                    }

                    else -> {
                        ExplorerScreen(
                            viewModel = explorerViewModel,
                            onOpenSearch = { showSearch = true },
                        )
                    }
                }
            }
        }
    }
}
