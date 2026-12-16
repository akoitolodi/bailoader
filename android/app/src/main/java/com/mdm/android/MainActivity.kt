package com.mdm.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.mdm.android.browser.BrowserSession
import com.mdm.android.browser.SnifferBrowserScreen
import com.mdm.android.engine.DownloadRepository
import com.mdm.android.ui.downloads.DownloadsScreen
import com.mdm.android.ui.settings.SettingsScreen
import com.mdm.android.ui.theme.MdmTheme

class MainActivity : ComponentActivity() {

    private var selectedTab by mutableIntStateOf(0)
    private var pendingBrowserUrl by mutableStateOf<String?>(null)

    private val requestNotifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        maybeAskNotificationPermission()
        applyIntentRouting(intent)

        setContent {
            MdmTheme {
                MdmMainShell(
                    selectedTab = selectedTab,
                    onSelectTab = { selectedTab = it },
                    pendingBrowserUrl = pendingBrowserUrl,
                    onConsumedBrowserUrl = { pendingBrowserUrl = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIntentRouting(intent)
    }

    override fun onDestroy() {
        BrowserSession.destroyAll()
        super.onDestroy()
    }

    private fun applyIntentRouting(intent: Intent?) {
        when (intent?.getStringExtra("tab")) {
            "downloads" -> selectedTab = 1
            "settings" -> selectedTab = 2
            "browser" -> selectedTab = 0
        }
        val openUrl = intent?.getStringExtra("open_url")
        if (!openUrl.isNullOrBlank()) {
            selectedTab = 0
            pendingBrowserUrl = openUrl
        }
    }

    private fun maybeAskNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun MdmMainShell(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    pendingBrowserUrl: String?,
    onConsumedBrowserUrl: () -> Unit
) {
    val tasks by DownloadRepository.tasks.collectAsState()
    val activeCount = tasks.count { it.isActive }

    BackHandler(enabled = selectedTab != 0) {
        onSelectTab(0)
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { onSelectTab(0) },
                    icon = { Icon(Icons.Rounded.Public, contentDescription = "Browser") },
                    label = { Text("Browser") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { onSelectTab(1) },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (activeCount > 0) {
                                    Badge { Text(activeCount.toString()) }
                                }
                            }
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = "Downloads")
                        }
                    },
                    label = { Text("Downloads") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { onSelectTab(2) },
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = "Settings") },
                    label = { Text("Settings") }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> SnifferBrowserScreen(
                    onOpenDownloadsTab = { onSelectTab(1) },
                    pendingOpenUrl = pendingBrowserUrl,
                    onConsumedOpenUrl = onConsumedBrowserUrl
                )
                1 -> DownloadsScreen()
                2 -> SettingsScreen()
            }
        }
    }
}
