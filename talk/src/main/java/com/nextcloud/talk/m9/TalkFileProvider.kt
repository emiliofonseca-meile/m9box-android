/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import androidx.core.content.FileProvider

/**
 * M9: the Talk shares files (camera photo, attachments, media viewer) through a FileProvider, and the host app
 * already declares one. The manifest merger keys providers by class name, so the Talk's own needs its own class.
 * The authority is the application id, as upstream's code builds it (getUriForFile(context, packageName, ...)).
 */
class TalkFileProvider : FileProvider()
