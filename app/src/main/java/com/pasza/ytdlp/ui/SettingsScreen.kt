package com.pasza.ytdlp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.pasza.ytdlp.BuildConfig
import com.pasza.ytdlp.download.DownloadNetworkMode
import com.pasza.ytdlp.download.DownloadNetworkSettings
import com.pasza.ytdlp.download.VersionInfo
import com.pasza.ytdlp.web.WebServerSettings
import com.pasza.ytdlp.web.WebServerState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    version: VersionInfo?,
    state: YtDlpUpdateState,
    queueBusy: Boolean,
    webState: WebServerState,
    onUpgrade: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val busy = state is YtDlpUpdateState.Checking ||
        state is YtDlpUpdateState.Downloading ||
        state is YtDlpUpdateState.Installing
    var password by remember { mutableStateOf(WebServerSettings.password(context)) }
    var passwordVisible by remember { mutableStateOf(false) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var passwordSaved by remember { mutableStateOf(false) }
    var networkMode by remember { mutableStateOf(DownloadNetworkSettings.mode(context)) }
    var networkExpanded by remember { mutableStateOf(false) }

    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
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
                "Download network",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Which network use for video downloads. Other app " +
                    "connections always use the system default.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ExposedDropdownMenuBox(
                expanded = networkExpanded,
                onExpandedChange = { networkExpanded = it },
            ) {
                OutlinedTextField(
                    value = networkMode.label,
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    label = { Text("Network") },
                    trailingIcon = {
                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = networkExpanded)
                    },
                    modifier = Modifier
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth(),
                )
                ExposedDropdownMenu(
                    expanded = networkExpanded,
                    onDismissRequest = { networkExpanded = false },
                ) {
                    DownloadNetworkMode.entries.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(mode.label) },
                            onClick = {
                                networkMode = mode
                                DownloadNetworkSettings.setMode(context, mode)
                                networkExpanded = false
                            },
                        )
                    }
                }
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
            Spacer(Modifier.height(16.dp))
        }
    }
}
