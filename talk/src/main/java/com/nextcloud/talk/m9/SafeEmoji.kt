/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import androidx.emoji2.text.EmojiCompat

/**
 * The emoji font is downloadable (Google Play services), so EmojiCompat may be missing (no Play services),
 * still loading (cold start, push) or failed. get() throws when it is not configured and process() throws until
 * the load succeeded; both would crash the chat, the notification or the mention chip. Every use goes through
 * here: without the font the text comes back unchanged and the system draws the emoji.
 *
 * Without Play services (or its font provider) DefaultEmojiCompatConfig.create() is null. EmojiCompat must still be
 * configured, in the FAILED state: the EmojiTextViews of the layouts call EmojiCompat.get() on every setText and throw
 * "EmojiCompat is not initialized" otherwise (the EmojiCompatInitializer that did it is removed from the manifest).
 */
object SafeEmoji {
    /** [config] is DefaultEmojiCompatConfig.create(): null means no font provider, so the load fails on purpose. */
    @JvmStatic
    fun init(config: EmojiCompat.Config?) {
        val c = config ?: object : EmojiCompat.Config(
            EmojiCompat.MetadataRepoLoader { it.onFailed(IllegalStateException("no emoji font provider")) }
        ) {}
        c.setReplaceAll(true)
        EmojiCompat.init(c)
    }

    @JvmStatic
    fun ready(): Boolean =
        EmojiCompat.isConfigured() && EmojiCompat.get().loadState == EmojiCompat.LOAD_STATE_SUCCEEDED

    @JvmStatic
    fun process(text: CharSequence?): CharSequence? =
        if (text == null || !ready()) text else EmojiCompat.get().process(text)
}
