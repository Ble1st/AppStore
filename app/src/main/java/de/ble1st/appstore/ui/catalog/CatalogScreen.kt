package de.ble1st.appstore.ui.catalog

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.ble1st.appstore.data.CatalogEntry

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreen(viewModel: CatalogViewModel, onOpenSettings: () -> Unit) {
    val state by viewModel.uiState.collectAsState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    var selectedEntry by remember { mutableStateOf<CatalogEntry?>(null) }
    
    val showUpdateAll = state.entries.any { state.appStatuses[it.packageName] is AppStatus.UpdateAvailable }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text("App Store") },
                actions = {
                    if (showUpdateAll) {
                        TextButton(onClick = { viewModel.updateAll() }) {
                            Text("Update All")
                        }
                    }
                    IconButton(onClick = viewModel::refresh) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Aktualisieren")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Einstellungen")
                    }
                },
                scrollBehavior = scrollBehavior
            )
        },
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                state.loading -> CircularProgressIndicator()
                state.entries.isEmpty() -> EmptyState()
                else -> LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                    items(state.entries) { entry ->
                        val status = state.appStatuses[entry.packageName] ?: AppStatus.NotInstalled
                        AppCard(
                            entry = entry,
                            status = status,
                            onClick = { selectedEntry = entry },
                            onInstallOrUpdate = { viewModel.installOrUpdateApp(entry) },
                            onOpen = { viewModel.openApp(entry.packageName) }
                        )
                    }
                }
            }
        }
    }

    if (selectedEntry != null) {
        val entry = selectedEntry!!
        val status = state.appStatuses[entry.packageName] ?: AppStatus.NotInstalled
        ModalBottomSheet(onDismissRequest = { selectedEntry = null }) {
            AppDetailSheet(
                entry = entry,
                status = status,
                onInstallOrUpdate = { viewModel.installOrUpdateApp(entry) },
                onOpen = { viewModel.openApp(entry.packageName) }
            )
        }
    }
}

@Composable
fun AppCard(
    entry: CatalogEntry,
    status: AppStatus,
    onClick: () -> Unit,
    onInstallOrUpdate: () -> Unit,
    onOpen: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(16.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(entry.displayName, style = MaterialTheme.typography.titleMedium)
                Text(entry.versionName, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(modifier = Modifier.width(16.dp))
            AppStatusButton(
                status = status,
                onInstallOrUpdate = onInstallOrUpdate,
                onOpen = onOpen
            )
        }
    }
}

@Composable
fun AppStatusButton(
    status: AppStatus,
    onInstallOrUpdate: () -> Unit,
    onOpen: () -> Unit
) {
    when (status) {
        is AppStatus.NotInstalled -> {
            Button(onClick = onInstallOrUpdate) {
                Text("Install")
            }
        }
        is AppStatus.UpdateAvailable -> {
            Button(onClick = onInstallOrUpdate) {
                Text("Update")
            }
        }
        is AppStatus.Installed -> {
            OutlinedButton(onClick = onOpen) {
                Text("Open")
            }
        }
        is AppStatus.Installing -> {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(36.dp))
                Icon(Icons.Filled.Download, contentDescription = "Installing", modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
fun AppDetailSheet(
    entry: CatalogEntry,
    status: AppStatus,
    onInstallOrUpdate: () -> Unit,
    onOpen: () -> Unit
) {
    val context = LocalContext.current
    val sizeStr = Formatter.formatShortFileSize(context, entry.sizeBytes)
    
    // Get installed version
    var installedVersion = ""
    try {
        val pm = context.packageManager
        val info = pm.getPackageInfo(entry.packageName, 0)
        installedVersion = info.versionName ?: info.longVersionCode.toString()
    } catch (e: Exception) {
    }

    Column(modifier = Modifier.padding(16.dp).fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(entry.displayName, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            AppStatusButton(status = status, onInstallOrUpdate = onInstallOrUpdate, onOpen = onOpen)
        }
        
        Spacer(modifier = Modifier.height(8.dp))
        
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.background(Color(0xFFE8F5E9), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
            Icon(Icons.Filled.VerifiedUser, contentDescription = "Verified", tint = Color(0xFF2E7D32), modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Cryptographically Verified", color = Color(0xFF2E7D32), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(16.dp))
        
        Text("Size: $sizeStr", style = MaterialTheme.typography.bodyMedium)
        if (installedVersion.isNotEmpty()) {
            Text("Version: $installedVersion -> ${entry.versionName}", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text("Version: ${entry.versionName}", style = MaterialTheme.typography.bodyMedium)
        }

        Spacer(modifier = Modifier.height(16.dp))
        Text("Changelog", style = MaterialTheme.typography.titleMedium)
        Spacer(modifier = Modifier.height(8.dp))
        
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
            item {
                BasicMarkdown(entry.changelog)
            }
        }
        Spacer(modifier = Modifier.height(32.dp)) // padding for bottom nav
    }
}

@Composable
fun BasicMarkdown(text: String) {
    val lines = text.split("\n")
    Column {
        for (line in lines) {
            when {
                line.startsWith("# ") -> {
                    Text(line.removePrefix("# "), fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                }
                line.startsWith("## ") -> {
                    Text(line.removePrefix("## "), fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                }
                line.startsWith("### ") -> {
                    Text(line.removePrefix("### "), fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                }
                line.startsWith("- ") || line.startsWith("* ") -> {
                    Row(modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 2.dp)) {
                        Text("• ", fontWeight = FontWeight.Bold)
                        Text(line.substring(2))
                    }
                }
                line.isNotBlank() -> {
                    Text(line, modifier = Modifier.padding(vertical = 2.dp))
                }
            }
        }
    }
}

@Composable
private fun EmptyState() {
    Column(
        modifier = Modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            Icons.Filled.Store,
            contentDescription = null,
            modifier = Modifier.size(120.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        )
        Text(
            "Noch gähnende Leere hier",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
