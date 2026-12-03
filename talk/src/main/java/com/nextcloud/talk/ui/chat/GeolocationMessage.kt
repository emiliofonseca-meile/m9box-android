/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2017-2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.nextcloud.talk.ui.chat

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.nextcloud.talk.chat.ui.model.ChatMessageUi
import com.nextcloud.talk.chat.ui.model.MessageTypeContent

// M9: upstream draws an OpenStreetMap preview with MapLibre. The map (and MapLibre) is out of this phase
// (design section 8, location is "Fase 4"); a shared place shows its name and opens the device's maps app.
@Composable
fun GeolocationMessage(
    typeContent: MessageTypeContent.Geolocation,
    message: ChatMessageUi,
    isOneToOneConversation: Boolean = false,
    conversationThreadId: Long? = null
) {
    MessageScaffold(
        uiMessage = message,
        isOneToOneConversation = isOneToOneConversation,
        conversationThreadId = conversationThreadId,
        forceTimeBelow = true,
        includePadding = false,
        content = {
            GeolocationContent(typeContent = typeContent)
        }
    )
}

@Composable
fun GeolocationContent(typeContent: MessageTypeContent.Geolocation) {
    val context = LocalContext.current
    val highlightSearchTerm = LocalHighlightSearchTerm.current
    Column(modifier = Modifier.clickable { openGeoLink(context, typeContent.id) }) {
        val name = typeContent.name.ifEmpty { "${typeContent.lat}, ${typeContent.lon}" }
        Text(
            text = rememberSearchHighlightedText(name, highlightSearchTerm),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            color = colorScheme.primary,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

private fun openGeoLink(context: Context, geoLink: String) {
    if (geoLink.isNotEmpty()) {
        val geoLinkWithMarker = geoLink.replace("geo:", "geo:0,0?q=")
        val browserIntent = Intent(Intent.ACTION_VIEW, geoLinkWithMarker.toUri())
        browserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(browserIntent)
    }
}
