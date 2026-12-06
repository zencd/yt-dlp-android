package com.pasza.ytdlp.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pasza.ytdlp.BuildConfig
import com.pasza.ytdlp.data.DownloadJob
import com.pasza.ytdlp.data.JobStatus
import com.pasza.ytdlp.download.EnqueueResult
import com.pasza.ytdlp.download.FilePublisher
import com.pasza.ytdlp.download.NotificationHelper
import com.pasza.ytdlp.download.VersionInfo
import com.pasza.ytdlp.log.AppLog
import com.pasza.ytdlp.web.WebServerController
import com.pasza.ytdlp.web.WebServerSettings
import com.pasza.ytdlp.web.WebServerState
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadScreen(
    viewModel: MainViewModel,
    onRequestNotifications: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val version by viewModel.version.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val webState by WebServerController.state.collectAsStateWithLifecycle()
    val notifications = rememberNotificationsEnabled()
    val batteryIgnoring = rememberBatteryExemption()
    var showAddDialog by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val queueBusy = jobs.any { it.status.isActive || it.status == JobStatus.QUEUED }

    LaunchedEffect(webState) {
        when (val state = webState) {
            is WebServerState.Running ->
                snackbar.showSnackbar("Web server running at ${state.url}")
            is WebServerState.Error ->
                snackbar.showSnackbar("Web server error: ${state.message}")
            else -> Unit
        }
    }

    fun openJob(job: DownloadJob) {
        val uriString = job.outputUri ?: return
        val mime = FilePublisher.mimeFor(job.outputName ?: "")
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(uriString), mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            scope.launch { snackbar.showSnackbar("No app can open this file type") }
        } catch (t: Throwable) {
            scope.launch { snackbar.showSnackbar("Could not open file: ${t.message}") }
        }
    }

    fun shareLog() {
        val file = viewModel.logFile()
        if (file == null || !file.exists()) {
            scope.launch { snackbar.showSnackbar("Log file does not exist yet") }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "yt-dlp UI log")
                clipData = android.content.ClipData.newRawUri("yt-dlp log", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share log"))
        } catch (t: Throwable) {
            scope.launch { snackbar.showSnackbar("Could not share log: ${t.message}") }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Downloads", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = version?.let { "yt-dlp ${it.ytDlp} • Python ${it.python}" }
                                ?: "yt-dlp • loading version…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Settings") },
                            onClick = {
                                menuOpen = false
                                viewModel.resetUpdateState()
                                showSettings = true
                            },
                        )
                        val webRunning = webState is WebServerState.Running ||
                            webState is WebServerState.Starting ||
                            webState is WebServerState.Stopping
                        DropdownMenuItem(
                            text = { Text(if (webRunning) "Stop web server" else "Start web server") },
                            onClick = {
                                menuOpen = false
                                if (webRunning) {
                                    WebServerController.stop(context)
                                } else {
                                    WebServerController.start(context)
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Share log") },
                            onClick = { menuOpen = false; shareLog() },
                        )
                        DropdownMenuItem(
                            text = { Text("Battery settings") },
                            onClick = { menuOpen = false; onOpenBatterySettings() },
                        )
                        DropdownMenuItem(
                            text = { Text("Android app settings") },
                            onClick = { menuOpen = false; onOpenAppSettings() },
                        )
                        if (jobs.any { it.status.isFinished }) {
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Clear finished") },
                                onClick = { menuOpen = false; viewModel.clearFinished() },
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showAddDialog = true },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("Add") },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 104.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!notifications || !batteryIgnoring) {
                item("reliability") {
                    ReliabilityCard(
                        notificationsEnabled = notifications,
                        batteryIgnoring = batteryIgnoring,
                        onRequestNotifications = onRequestNotifications,
                        onOpenBatterySettings = onOpenBatterySettings,
                    )
                }
            }

            if (jobs.isEmpty()) {
                item("empty") { EmptyState() }
            } else {
                items(jobs, key = { it.id }) { job ->
                    DownloadCard(
                        job = job,
                        onPause = { viewModel.pause(job.id) },
                        onResume = { viewModel.resume(job.id) },
                        onStop = { viewModel.stop(job.id) },
                        onRemove = { viewModel.remove(job.id) },
                        onOpen = { openJob(job) },
                    )
                }
                item("footer") {
                    val logPath = viewModel.logFile()?.absolutePath ?: "unavailable"
                    Text(
                        text = "Videos are saved to Downloads/YTDLP. Log: $logPath",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddUrlDialog(
            onDismiss = { showAddDialog = false },
            onAdd = { input ->
                val message = addResultMessage(viewModel.addUrls(input))
                showAddDialog = false
                scope.launch { snackbar.showSnackbar(message) }
            },
        )
    }

    if (showSettings) {
        SettingsDialog(
            version = version,
            state = updateState,
            queueBusy = queueBusy,
            webState = webState,
            onUpgrade = viewModel::upgradeYtDlp,
            onDismiss = { showSettings = false },
        )
    }
}

@Composable
private fun SettingsDialog(
    version: VersionInfo?,
    state: YtDlpUpdateState,
    queueBusy: Boolean,
    webState: WebServerState,
    onUpgrade: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val busy = state is YtDlpUpdateState.Checking ||
        state is YtDlpUpdateState.Downloading ||
        state is YtDlpUpdateState.Installing
    var password by remember { mutableStateOf(WebServerSettings.password(context)) }
    var passwordVisible by remember { mutableStateOf(false) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var passwordSaved by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "App",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.bodyMedium,
                )
                HorizontalDivider()
                Text(
                    "yt-dlp",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = version?.let {
                        val origin = if (it.source == "updated") "downloaded update" else "bundled with app"
                        "Installed: ${it.ytDlp} ($origin, Python ${it.python})"
                    } ?: "Installed: loading version…",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Downloads the newest official yt-dlp release from PyPI and starts using it " +
                        "for new downloads. No app reinstall needed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                when (state) {
                    YtDlpUpdateState.Idle -> Unit
                    YtDlpUpdateState.Checking -> Text(
                        "Checking PyPI for the latest version…",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    is YtDlpUpdateState.Downloading -> Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "Downloading yt-dlp ${state.version}… ${state.percent}%",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        LinearProgressIndicator(
                            progress = { (state.percent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    is YtDlpUpdateState.Installing -> Text(
                        "Installing yt-dlp ${state.version}…",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    is YtDlpUpdateState.UpToDate -> Text(
                        "yt-dlp ${state.version} is already the latest version.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    is YtDlpUpdateState.Updated -> Text(
                        "Updated from ${state.from} to ${state.to}. New downloads use it now.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    is YtDlpUpdateState.Failed -> Text(
                        state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (queueBusy) {
                    Text(
                        "Finish or stop the current download before upgrading.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(
                    onClick = onUpgrade,
                    enabled = !busy && !queueBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (busy) "Upgrading…" else "Upgrade yt-dlp")
                }

                HorizontalDivider()
                Text(
                    "Web server",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = when (webState) {
                        WebServerState.Stopped -> "Stopped"
                        WebServerState.Starting -> "Starting…"
                        WebServerState.Stopping -> "Stopping…"
                        is WebServerState.Running -> "Running at ${webState.url}"
                        is WebServerState.Error -> "Error: ${webState.message}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (webState is WebServerState.Error) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
                Text(
                    "Start or stop it from the ⋮ menu. Every API request must send this " +
                        "password as a Bearer token (or use it as the HTTP Basic password).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        passwordError = null
                        passwordSaved = false
                    },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        TextButton(onClick = { passwordVisible = !passwordVisible }) {
                            Text(if (passwordVisible) "Hide" else "Show")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                passwordError?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (passwordSaved) {
                    Text(
                        "Password saved.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            password = WebServerSettings.generatePassword()
                            passwordError = null
                            passwordSaved = false
                        },
                    ) { Text("Generate") }
                    Button(
                        onClick = {
                            val saved = WebServerSettings.setPassword(context, password)
                            if (saved) {
                                password = password.trim()
                                passwordError = null
                                passwordSaved = true
                            } else {
                                passwordError = "Use at least " +
                                    "${WebServerSettings.MIN_PASSWORD_LENGTH} characters."
                                passwordSaved = false
                            }
                        },
                    ) { Text("Save password") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun ReliabilityCard(
    notificationsEnabled: Boolean,
    batteryIgnoring: Boolean,
    onRequestNotifications: () -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Notifications,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Keep downloads alive",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                "Android can kill or freeze long downloads. This app runs a foreground " +
                    "service and holds a wake lock. For best results allow notifications " +
                    "and exempt the app from battery optimization.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "On OnePlus/Oppo also enable Auto-launch and allow background activity " +
                    "in App info → Battery.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!notificationsEnabled) {
                    Button(onClick = onRequestNotifications) {
                        Text("Allow notifications")
                    }
                }
                if (!batteryIgnoring) {
                    OutlinedButton(onClick = onOpenBatterySettings) {
                        Text("Battery settings")
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 72.dp, start = 24.dp, end = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxSize(),
            ) {}
            Icon(
                Icons.Default.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp),
            )
        }
        Text(
            "No downloads yet",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Tap Add to paste a video URL. One download runs at a time; the rest wait " +
                "in the queue and start automatically.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DownloadCard(
    job: DownloadJob,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onRemove: () -> Unit,
    onOpen: () -> Unit,
) {
    val statusColor = statusColor(job.status)
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 16.dp, horizontal=0.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = job.displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .padding(0.dp),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = statusColor,
                                modifier = Modifier.fillMaxSize(),
                            ) {}
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = statusLabel(job),
                            style = MaterialTheme.typography.labelMedium,
                            color = statusColor,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Text(
                    text = "${job.percent}%",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = statusColor,
                )
            }

            LinearProgressIndicator(
                progress = { (job.progress / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = statusColor,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (job.totalBytes > 0) {
                    Text(
                        "${formatBytes(job.downloadedBytes, "%.3f")} / ${formatBytes(job.totalBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (job.speedBytesPerSecond > 0) {
                    Text(
                        NotificationHelper.formatSpeed(job.speedBytesPerSecond),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                job.etaSeconds?.takeIf { it > 0 }?.let {
                    Text(
                        "ETA ${NotificationHelper.formatEta(it)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val detail = when (job.status) {
                JobStatus.COMPLETED -> job.outputPath?.let { "Saved to $it" }
                JobStatus.FAILED -> job.error
                else -> job.message.ifBlank { null }
            }
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (job.status == JobStatus.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (job.status) {
                    JobStatus.QUEUED, JobStatus.FETCHING, JobStatus.DOWNLOADING -> {
                        FilledTonalButton(onClick = onPause) {
                            Text("Pause")
                        }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = onStop) { Text("Stop") }
                    }
                    JobStatus.PROCESSING -> {
                        TextButton(onClick = onStop) { Text("Stop") }
                    }
                    JobStatus.PAUSED -> {
                        FilledTonalButton(onClick = onResume) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Resume")
                        }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = onStop) { Text("Stop") }
                    }
                    JobStatus.STOPPING -> {
                        TextButton(onClick = {}, enabled = false) { Text("Stopping…") }
                    }
                    JobStatus.COMPLETED -> {
                        if (job.outputUri != null) {
                            FilledTonalButton(onClick = onOpen) { Text("Open") }
                            Spacer(Modifier.width(8.dp))
                        }
                        TextButton(onClick = onRemove) { Text("Remove") }
                    }
                    JobStatus.FAILED -> {
                        FilledTonalButton(onClick = onResume) { Text("Retry") }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = onRemove) { Text("Remove") }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddUrlDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    val clipboard = LocalClipboardManager.current
    var url by remember { mutableStateOf("") }
    val valid = splitUrlInput(url).any(::isHttpUrl)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add URLs") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Video URLs") },
                    placeholder = { Text("https://www.youtube.com/watch?v=…") },
                    singleLine = false,
                    minLines = 3,
                    maxLines = 6,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        clipboard.getText()?.text?.trim()?.let { if (it.isNotEmpty()) url = it }
                    }) { Text("Paste") }
                    TextButton(onClick = { url = "" }) { Text("Clear") }
                }
                Text(
                    "Paste one or more URLs separated by spaces or newlines. " +
                        "Each video is downloaded at the best quality and saved to " +
                        "Downloads/YTDLP.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(url) },
                enabled = valid,
            ) { Text("Add") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private fun addResultMessage(results: List<EnqueueResult>): String {
    if (results.isEmpty()) return "No URLs found"
    if (results.size == 1) {
        return when (results.single()) {
            is EnqueueResult.Queued -> "Added to queue"
            EnqueueResult.DuplicateUrl -> "Already in the download list"
            EnqueueResult.UnsupportedUrl -> "Unsupported URL"
        }
    }
    val queued = results.count { it is EnqueueResult.Queued }
    val duplicates = results.count { it is EnqueueResult.DuplicateUrl }
    val unsupported = results.count { it is EnqueueResult.UnsupportedUrl }
    val parts = buildList {
        if (queued > 0) {
            add("Added $queued download${if (queued == 1) "" else "s"}")
        }
        if (duplicates > 0) {
            add("$duplicates already in the list")
        }
        if (unsupported > 0) {
            add("$unsupported unsupported")
        }
    }
    return parts.joinToString("; ")
}

@Composable
private fun rememberNotificationsEnabled(): Boolean {
    val context = LocalContext.current
    var enabled by remember {
        mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return enabled
}

@Composable
private fun rememberBatteryExemption(): Boolean {
    val context = LocalContext.current
    var ignoring by remember { mutableStateOf(isBatteryExempt(context)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ignoring = isBatteryExempt(context)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return ignoring
}

private fun isBatteryExempt(context: Context): Boolean {
    return try {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    } catch (_: Throwable) {
        false
    }
}

private fun statusLabel(job: DownloadJob): String = when (job.status) {
    JobStatus.QUEUED -> "Queued"
    JobStatus.FETCHING -> "Fetching info"
    JobStatus.DOWNLOADING -> job.phase.ifBlank { "Downloading" }
    JobStatus.PROCESSING -> job.phase.ifBlank { "Processing" }
    JobStatus.PAUSED -> "Paused"
    JobStatus.STOPPING -> "Stopping"
    JobStatus.COMPLETED -> "Saved"
    JobStatus.FAILED -> "Failed"
}

private fun statusColor(status: JobStatus): Color = when (status) {
    JobStatus.QUEUED -> Color(0xFF7E8CA8)
    JobStatus.FETCHING -> Color(0xFF64B5F6)
    JobStatus.DOWNLOADING -> Color(0xFF4F8CFF)
    JobStatus.PROCESSING -> Color(0xFFB388FF)
    JobStatus.PAUSED -> Color(0xFFFFC857)
    JobStatus.STOPPING -> Color(0xFFFF8A65)
    JobStatus.COMPLETED -> Color(0xFF3DDC97)
    JobStatus.FAILED -> Color(0xFFFF6B6B)
}

fun formatBytes(bytes: Long, numFormat: String?=null): String {
    val fmt = numFormat ?: "%.1f"
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024.0
        index++
    }
    return if (index == 0) {
        "${bytes} B"
    } else {
        String.format(Locale.US, "$fmt %s", value, units[index])
    }
}
