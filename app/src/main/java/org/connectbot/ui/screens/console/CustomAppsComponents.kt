/*
 * ConnectBot: simple, powerful, open-source SSH client for Android
 * Copyright 2026 Kenny Root
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.connectbot.ui.screens.console

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.connectbot.R
import org.connectbot.data.SyncCustomApp
import org.connectbot.transport.browser

// Follow the app's selected theme, which can differ from the system setting.
@Composable
private fun dark() = MaterialTheme.colorScheme.surface.luminance() < 0.5f

@Composable
internal fun AppsSurface(content: @Composable ColumnScope.() -> Unit) {
    val dark = dark()
    val colors = MaterialTheme.colorScheme.copy(
        primary = if (dark) Color(0xFF8CD6FF) else Color(0xFF006696),
        onPrimary = if (dark) Color(0xFF062E44) else Color.White,
        secondaryContainer = if (dark) Color(0xFF233E51) else Color(0xFFD9EEFE),
        onSecondaryContainer = if (dark) Color(0xFFAADCFF) else Color(0xFF03537F),
        surface = if (dark) Color(0xFF1B232C) else Color.White,
        onSurface = if (dark) Color(0xFFF0F4FA) else Color(0xFF152B3E),
        onSurfaceVariant = if (dark) Color(0xFFB1BFCC) else Color(0xFF516576),
        outlineVariant = if (dark) Color(0xFF333E49) else Color(0xFFE2EAF1),
    )
    val background = if (dark) Color(0xFF0E141B) else Color(0xFFF1F5F9)
    val wash = if (dark) Color(0xFF152C3E) else Color(0xFFE0F1FF)
    val edge = MaterialTheme.colorScheme.background
    MaterialTheme(colorScheme = colors) {
        Box(
            Modifier.fillMaxSize().background(Brush.verticalGradient(0f to edge, 0.15f to wash, 0.6f to background, 1f to edge)),
            contentAlignment = Alignment.TopCenter,
        ) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), content = content)
            }
        }
    }
}

@Composable
internal fun LoginPromptBackground() {
    // Inline SSH prompts have a translucent dark background intended for the terminal.
    Box(Modifier.fillMaxSize().background(Color(0xFF101820)))
}

@Composable
internal fun SessionLoading(destination: String, onBack: () -> Unit, onTerminal: (() -> Unit)? = null, showProgress: Boolean = true) {
    AppsSurface {
        SessionHeader(destination, onBack, onTerminal)
        if (!showProgress) {
            LoginPromptBackground()
            return@AppsSurface
        }
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp)
            Text(
                stringResource(if (onTerminal == null) R.string.notification_connecting else R.string.custom_apps_loading),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun SessionHeader(destination: String, onBack: () -> Unit, onTerminal: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.button_back))
        }
        if (onTerminal != null) {
            Spacer(Modifier.size(8.dp).background(appGreen(), CircleShape))
        }
        // A login address must remain readable without pushing the prompt off a short screen.
        val address = if (onTerminal == null) Modifier.heightIn(max = 88.dp).verticalScroll(rememberScrollState()) else Modifier
        Text(
            destination,
            Modifier.weight(1f).padding(horizontal = 8.dp).then(address),
            style = MaterialTheme.typography.labelLarge,
            maxLines = if (onTerminal == null) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (onTerminal != null) {
            val compact = LocalDensity.current.fontScale > 1.3f
            val label = stringResource(R.string.custom_apps_terminal)
            FilledTonalButton(
                onClick = onTerminal,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 14.dp),
            ) {
                Icon(Icons.Default.Terminal, if (compact) label else null, Modifier.size(19.dp))
                if (!compact) {
                    Spacer(Modifier.width(7.dp))
                    Text(label)
                }
            }
        }
    }
}

@Composable
internal fun AppsHeading(count: Int, refreshEnabled: Boolean, refresh: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 5.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.custom_apps_title),
                Modifier.weight(1f, fill = false).semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            if (count > 0) {
                Text(
                    count.toString(),
                    Modifier.padding(start = 10.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
        IconButton(onClick = refresh, enabled = refreshEnabled) {
            Icon(Icons.Default.Refresh, stringResource(R.string.custom_apps_refresh))
        }
    }
}

@Composable
internal fun appGreen() = if (dark()) Color(0xFF6EE1B0) else Color(0xFF007454)

@Composable
internal fun appAmber() = if (dark()) Color(0xFFFFCB84) else Color(0xFF925000)

// The colour is a stable visual cue. Only the Sync flags determine the icon and actions.
@Composable
internal fun AppTile(app: SyncCustomApp, large: Boolean = false) {
    val tint = when (app.id.hashCode().mod(5)) {
        0 -> appGreen()
        1 -> if (dark()) Color(0xFF88DFF2) else Color(0xFF006982)
        2 -> if (dark()) Color(0xFFFFBE79) else Color(0xFFAE5000)
        3 -> if (dark()) Color(0xFFC4B6FF) else Color(0xFF6942B6)
        else -> if (dark()) Color(0xFFFFAFC9) else Color(0xFFAC345D)
    }
    val glyph = when {
        app.interactive -> Icons.Default.Terminal
        app.browser -> Icons.Default.Language
        else -> Icons.Default.Hub
    }
    Box(
        Modifier.size(if (large) 58.dp else 44.dp).background(tint.copy(alpha = 0.13f), RoundedCornerShape(32)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(glyph, null, Modifier.size(if (large) 30.dp else 24.dp), tint = tint)
    }
}

@Composable
internal fun AppAction(labelId: Int, name: String, enabled: Boolean, action: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(labelId)
    val colors = MaterialTheme.colorScheme
    val primary = labelId == R.string.custom_apps_launch_app || labelId == R.string.custom_apps_open
    Button(
        onClick = action,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = "$label $name" },
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        colors = if (primary) {
            ButtonDefaults.buttonColors()
        } else {
            ButtonDefaults.buttonColors(
                containerColor = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
            )
        },
    ) {
        Text(label, Modifier.weight(1f, fill = false))
        if (labelId == R.string.custom_apps_open) {
            Spacer(Modifier.width(6.dp))
            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(16.dp))
        }
    }
}
