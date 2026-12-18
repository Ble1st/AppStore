package de.ble1st.appstore.ui.catalog

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ble1st.appstore.R
import de.ble1st.appstore.data.CatalogEntry
import de.ble1st.appstore.data.InstallEvents
import de.ble1st.appstore.data.SignerRejection
import de.ble1st.appstore.ui.theme.AppStoreTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreen(viewModel: CatalogViewModel, onOpenSettings: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingActions by InstallEvents.pendingActions.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    // Texte konfigurationsbewusst auflösen (Sprachwechsel zur Laufzeit), nicht über den Context.
    val resources = LocalResources.current
    var selectedPackage by rememberSaveable { mutableStateOf<String?>(null) }

    val showUpdateAll = state.entries.any { state.appStatuses[it.packageName] is AppStatus.UpdateAvailable }

    // Extern (de)installierte Apps beim Zurückkehren berücksichtigen.
    LifecycleResumeEffect(Unit) {
        viewModel.updateAppStatuses()
        onPauseOrDispose { }
    }

    // Bestätigungsdialog des Systems (STATUS_PENDING_USER_ACTION) aus der sichtbaren Oberfläche
    // starten – aus dem Receiver im Hintergrund würde Android den Start blockieren.
    val pending = pendingActions.firstOrNull()
    LaunchedEffect(pending?.sessionId) {
        val action = pending ?: return@LaunchedEffect
        InstallEvents.consumePendingAction(action.sessionId)
        try {
            context.startActivity(action.confirmIntent)
        } catch (e: ActivityNotFoundException) {
            Log.e("CatalogScreen", "Bestätigungsdialog für Session ${action.sessionId} nicht startbar", e)
            snackbarHostState.showSnackbar(resources.getString(R.string.install_confirm_unavailable))
        }
    }

    val message = state.message
    LaunchedEffect(message?.id) {
        val msg = message ?: return@LaunchedEffect
        val text = if (msg.arg != null) resources.getString(msg.textRes, msg.arg) else resources.getString(msg.textRes)
        snackbarHostState.showSnackbar(text)
        viewModel.messageShown(msg.id)
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.catalog_title)) },
                actions = {
                    if (showUpdateAll) {
                        TextButton(onClick = viewModel::updateAll) {
                            Text(stringResource(R.string.action_update_all))
                        }
                    }
                    IconButton(onClick = viewModel::refresh) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.action_refresh))
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.action_settings))
                    }
                },
                scrollBehavior = scrollBehavior
            )
        },
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                state.loading -> CircularProgressIndicator()
                state.entries.isEmpty() -> EmptyState(state.notice, state.source)
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                ) {
                    item(key = "catalog_header") {
                        CatalogHeader(
                            timestamp = state.catalogTimestamp,
                            fromCache = state.fromCache,
                            source = state.source,
                        )
                    }
                    items(state.entries, key = { it.packageName }) { entry ->
                        val status = state.appStatuses[entry.packageName] ?: AppStatus.NotInstalled
                        AppCard(
                            entry = entry,
                            status = status,
                            onClick = { selectedPackage = entry.packageName },
                            onInstallOrUpdate = { viewModel.installOrUpdateApp(entry) },
                            onOpen = { viewModel.openApp(entry.packageName) },
                            rejection = state.signerRejections[entry.packageName],
                        )
                    }
                }
            }
        }
    }

    val selectedEntry = state.entries.firstOrNull { it.packageName == selectedPackage }
    if (selectedEntry != null) {
        val status = state.appStatuses[selectedEntry.packageName] ?: AppStatus.NotInstalled
        ModalBottomSheet(onDismissRequest = { selectedPackage = null }) {
            AppDetailSheet(
                entry = selectedEntry,
                status = status,
                installedVersion = state.installedVersions[selectedEntry.packageName],
                verified = selectedEntry.packageName in state.verifiedPackages,
                onInstallOrUpdate = { viewModel.installOrUpdateApp(selectedEntry) },
                onOpen = { viewModel.openApp(selectedEntry.packageName) },
                rejection = state.signerRejections[selectedEntry.packageName],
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
    onOpen: () -> Unit,
    rejection: SignerRejection? = null,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clickable(
                onClickLabel = stringResource(R.string.a11y_open_details),
                role = Role.Button,
                onClick = onClick,
            )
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
                onOpen = onOpen,
                rejection = rejection,
            )
        }
    }
}

@Composable
fun AppStatusButton(
    status: AppStatus,
    onInstallOrUpdate: () -> Unit,
    onOpen: () -> Unit,
    rejection: SignerRejection? = null,
) {
    // Sperre vor jedem Status: Ein Eintrag mit fremder Signatur ist weder installierbar noch
    // „geöffnet“ – die Begründung steht als Beschriftung am Knopf.
    if (rejection != null) {
        OutlinedButton(onClick = {}, enabled = false) {
            Text(stringResource(rejection.shortLabelRes()))
        }
        return
    }
    when (status) {
        is AppStatus.NotInstalled -> {
            Button(onClick = onInstallOrUpdate) {
                Text(stringResource(R.string.action_install))
            }
        }
        is AppStatus.UpdateAvailable -> {
            Button(onClick = onInstallOrUpdate) {
                Text(stringResource(R.string.action_update))
            }
        }
        is AppStatus.Installed -> {
            OutlinedButton(onClick = onOpen) {
                Text(stringResource(R.string.action_open))
            }
        }
        is AppStatus.Queued, is AppStatus.Installing -> {
            val description = stringResource(
                if (status is AppStatus.Queued) R.string.status_queued else R.string.status_installing
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(48.dp).semantics { contentDescription = description }
            ) {
                CircularProgressIndicator(modifier = Modifier.size(36.dp))
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
fun AppDetailSheet(
    entry: CatalogEntry,
    status: AppStatus,
    installedVersion: String?,
    verified: Boolean,
    onInstallOrUpdate: () -> Unit,
    onOpen: () -> Unit,
    rejection: SignerRejection? = null,
) {
    val context = LocalContext.current
    val sizeStr = remember(entry.sizeBytes) { Formatter.formatShortFileSize(context, entry.sizeBytes) }

    Column(modifier = Modifier.padding(16.dp).fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(entry.displayName, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            AppStatusButton(
                status = status,
                onInstallOrUpdate = onInstallOrUpdate,
                onOpen = onOpen,
                rejection = rejection,
            )
        }

        if (rejection != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                stringResource(rejection.detailRes()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }

        // Nur nach tatsächlich bestandener Prüfung dieser Installation – eine Sicherheitsanzeige,
        // die ungeprüft erscheint, ist schlimmer als keine.
        if (verified) {
            Spacer(modifier = Modifier.height(8.dp))
            VerifiedBadge()
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(stringResource(R.string.detail_size, sizeStr), style = MaterialTheme.typography.bodyMedium)
        val versionText = if (!installedVersion.isNullOrEmpty() && installedVersion != entry.versionName) {
            stringResource(R.string.detail_version_update, installedVersion, entry.versionName)
        } else {
            stringResource(R.string.detail_version, entry.versionName)
        }
        Text(versionText, style = MaterialTheme.typography.bodyMedium)

        if (entry.changelog.isNotBlank()) {
            Spacer(modifier = Modifier.height(16.dp))
            Text(stringResource(R.string.detail_changelog), style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                item { BasicMarkdown(entry.changelog) }
            }
        }
        Spacer(modifier = Modifier.height(32.dp))
    }
}

@StringRes
private fun SignerRejection.shortLabelRes(): Int = when (this) {
    SignerRejection.NOT_A_TARGET -> R.string.signer_blocked_not_target
    SignerRejection.APPSTORE_SIGNER_UNKNOWN -> R.string.signer_blocked_unknown
    SignerRejection.MALFORMED_SIGNER -> R.string.signer_blocked_malformed
    SignerRejection.FOREIGN_SIGNER -> R.string.signer_blocked_foreign
}

@StringRes
private fun SignerRejection.detailRes(): Int = when (this) {
    SignerRejection.NOT_A_TARGET -> R.string.signer_detail_not_target
    SignerRejection.APPSTORE_SIGNER_UNKNOWN -> R.string.signer_detail_unknown
    SignerRejection.MALFORMED_SIGNER -> R.string.signer_detail_malformed
    SignerRejection.FOREIGN_SIGNER -> R.string.signer_detail_foreign
}

@Composable
private fun VerifiedBadge() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.shapes.small)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Icon(
            Icons.Filled.VerifiedUser,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            stringResource(R.string.detail_verified),
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
fun BasicMarkdown(text: String) {
    val lines = text.split("\n")
    val typography = MaterialTheme.typography
    Column {
        for (line in lines) {
            when {
                line.startsWith("# ") ->
                    Text(line.removePrefix("# "), style = typography.titleLarge, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                line.startsWith("## ") ->
                    Text(line.removePrefix("## "), style = typography.titleMedium, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                line.startsWith("### ") ->
                    Text(line.removePrefix("### "), style = typography.titleSmall, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                line.startsWith("- ") || line.startsWith("* ") -> {
                    Row(modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 2.dp)) {
                        Text("• ", fontWeight = FontWeight.Bold)
                        Text(line.substring(2))
                    }
                }
                line.isNotBlank() -> Text(line, modifier = Modifier.padding(vertical = 2.dp))
            }
        }
    }
}

/** Stand und Herkunft der Liste – macht sichtbar, ob man eine alte Kopie oder GitHub sieht. */
@Composable
private fun CatalogHeader(timestamp: Long, fromCache: Boolean, source: CatalogSource) {
    if (source == CatalogSource.RELEASES) {
        Text(
            text = stringResource(R.string.catalog_header_releases),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        return
    }
    if (timestamp <= 0) return
    val date = remember(timestamp) {
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
            .format(java.util.Date(timestamp * 1000))
    }
    Text(
        text = if (fromCache) stringResource(R.string.catalog_header_cached, date) else stringResource(R.string.catalog_header, date),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun EmptyState(notice: CatalogNotice = CatalogNotice.NONE, source: CatalogSource = CatalogSource.SERVER) {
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
            stringResource(R.string.empty_catalog),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val hint = when {
            source == CatalogSource.RELEASES && notice == CatalogNotice.NOT_LOADED -> R.string.empty_no_releases
            notice == CatalogNotice.NONE -> null
            notice == CatalogNotice.NO_SERVER -> R.string.empty_no_server
            notice == CatalogNotice.NO_KEY -> R.string.empty_no_key
            else -> R.string.empty_not_loaded
        }
        if (hint != null) {
            Text(
                stringResource(hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

private val previewEntry = CatalogEntry(
    id = "galerie",
    displayName = "Galerie",
    packageName = "de.ble1st.galerie",
    versionName = "1.2",
    versionCode = 12,
    sizeBytes = 8_400_000,
    sha256 = "0".repeat(64),
    downloadUrl = "https://beispiel.de/galerie.apk",
    changelog = "## 1.2\n- WebDAV-Liste repariert\n- Dunkles Design",
    signerSha256 = "1".repeat(64),
)

@Preview(showBackground = true)
@Preview(showBackground = true, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AppCardPreview() {
    AppStoreTheme(dynamicColor = false) {
        Column(Modifier.padding(8.dp)) {
            AppCard(previewEntry, AppStatus.NotInstalled, {}, {}, {})
            AppCard(previewEntry, AppStatus.UpdateAvailable, {}, {}, {})
            AppCard(previewEntry, AppStatus.Installing, {}, {}, {})
        }
    }
}

@Preview(showBackground = true, fontScale = 1.5f)
@Composable
private fun AppDetailSheetPreview() {
    AppStoreTheme(dynamicColor = false) {
        Surface {
            AppDetailSheet(previewEntry, AppStatus.Installed, installedVersion = "1.1", verified = true, onInstallOrUpdate = {}, onOpen = {})
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun EmptyStatePreview() {
    AppStoreTheme(dynamicColor = false) { EmptyState(CatalogNotice.NO_KEY) }
}
