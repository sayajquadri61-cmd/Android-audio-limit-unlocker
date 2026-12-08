package com.example.ui.screens

import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.AudioSettings
import com.example.ui.theme.CyanSignal

data class BrowserBookmark(
    val id: String,
    val label: String,
    val url: String,
)

val DEFAULT_BROWSER_BOOKMARKS = listOf(
    BrowserBookmark("youtube", "YouTube", "https://m.youtube.com"),
    BrowserBookmark("ytmusic", "YT Music", "https://music.youtube.com"),
    BrowserBookmark("soundcloud", "SoundCloud", "https://m.soundcloud.com"),
    BrowserBookmark("twitch", "Twitch", "https://m.twitch.tv"),
)

@Composable
fun BrowserPlayerScreen(
    webView: WebView?,
    webViewError: String?,
    currentUrl: String,
    pageProgress: Int,
    canGoBack: Boolean,
    canGoForward: Boolean,
    hookedMediaCount: Int,
    settings: AudioSettings,
    onNavigateUrl: (String) -> Unit,
    onToggleBoost: (Boolean) -> Unit,
    onResyncAudio: () -> Unit,
    onRetryInit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    var urlInput by remember(currentUrl) { mutableStateOf(currentUrl) }

    BackHandler(enabled = canGoBack && webView != null) {
        webView?.goBack()
    }

    val submitUrl: () -> Unit = {
        focusManager.clearFocus()
        val trimmed = urlInput.trim()
        if (trimmed.isNotEmpty()) {
            val normalized = when {
                trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
                trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
                else -> "https://m.youtube.com/results?search_query=${java.net.URLEncoder.encode(trimmed, "UTF-8")}"
            }
            onNavigateUrl(normalized)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Top Browser Control Bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = { if (webView?.canGoBack() == true) webView.goBack() },
                        enabled = canGoBack && webView != null,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }

                    IconButton(
                        onClick = { if (webView?.canGoForward() == true) webView.goForward() },
                        enabled = canGoForward && webView != null,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_forward_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = "Forward",
                        )
                    }

                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        singleLine = true,
                        placeholder = { Text("Search YouTube or enter URL") },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = { submitUrl() }),
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CyanSignal,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("browser_url_input"),
                    )

                    IconButton(
                        onClick = {
                            if (urlInput.trim() != currentUrl) {
                                submitUrl()
                            } else {
                                webView?.reload()
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_go_reload_button"),
                    ) {
                        Icon(
                            imageVector = if (urlInput.trim() != currentUrl) Icons.Default.PlayArrow else Icons.Default.Refresh,
                            contentDescription = "Go or Reload",
                        )
                    }
                }

                // Quick Bookmarks + Live 0ms WebAudio Boost Pill
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(end = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(DEFAULT_BROWSER_BOOKMARKS, key = { it.id }) { bm ->
                            val isActive = currentUrl.contains(bm.url.removePrefix("https://"))
                            FilterChip(
                                selected = isActive,
                                onClick = { onNavigateUrl(bm.url) },
                                label = {
                                    Text(
                                        text = bm.label,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("bookmark_${bm.id}"),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = CyanSignal.copy(alpha = 0.16f),
                                    selectedLabelColor = CyanSignal,
                                ),
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (settings.isGlobalBoostEnabled) CyanSignal.copy(alpha = 0.18f)
                        else MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(
                            1.dp,
                            if (settings.isGlobalBoostEnabled) CyanSignal else MaterialTheme.colorScheme.outline,
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable {
                                onToggleBoost(!settings.isGlobalBoostEnabled)
                                onResyncAudio()
                            }
                            .testTag("browser_boost_pill"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Bolt,
                                contentDescription = "Toggle WebAudio Boost",
                                tint = if (settings.isGlobalBoostEnabled) CyanSignal else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (settings.isGlobalBoostEnabled) {
                                    "+${String.format("%.1f", settings.preampGainDb)}dB (${hookedMediaCount})"
                                } else {
                                    "Boost Off"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (settings.isGlobalBoostEnabled) CyanSignal else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        if (pageProgress in 1..99) {
            LinearProgressIndicator(
                progress = { pageProgress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp),
                color = CyanSignal,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            if (webView != null) {
                AndroidView(
                    factory = {
                        (webView.parent as? ViewGroup)?.removeView(webView)
                        webView.apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (webViewError != null) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Public,
                        contentDescription = null,
                        tint = CyanSignal,
                        modifier = Modifier.size(40.dp),
                    )
                    Text(
                        text = "Built-in browser unavailable",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = webViewError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onRetryInit,
                        colors = ButtonDefaults.buttonColors(containerColor = CyanSignal),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("browser_retry_init_button"),
                    ) {
                        Text("Retry Browser")
                    }
                }
            } else {
                CircularProgressIndicator(color = CyanSignal)
            }
        }
    }
}
