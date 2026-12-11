/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.webrtc.PeerConnection
import org.webrtc.RtpParameters
import org.webrtc.RtpSender

/**
 * M9: what the camera sender may use. Before this the sender had no bitrate cap: one hardware H264 stream with
 * no room to degrade, so every dip of a mobile uplink became a freeze. The numbers follow the iPhone sender
 * (top simulcast layer 900 kbps at 640x480, NCCallController 100/300/900) and libwebrtc's own default start
 * (300 kbps, max 2.5 Mbps for 720p, far above a 4G/5G uplink under load).
 */
object M9VideoCaps {
    data class Caps(val width: Int, val height: Int, val fps: Int, val maxBitrateBps: Int)

    // Wi-Fi keeps the old capture; the cap only stops a runaway stream (720p ~1.2 Mbps, 480p ~0.9 Mbps).
    private const val WIFI_LANDSCAPE_BPS = 1_200_000
    private const val WIFI_PORTRAIT_BPS = 900_000
    private const val CELL_LANDSCAPE_BPS = 800_000
    private const val CELL_PORTRAIT_BPS = 600_000

    /** One cap per network, the landscape one: the sender does not know the rotation, and a 480p picture just uses less. */
    @JvmStatic
    fun senderCap(cellular: Boolean): Int = if (cellular) CELL_LANDSCAPE_BPS else WIFI_LANDSCAPE_BPS

    @JvmStatic
    fun forNetwork(cellular: Boolean, portrait: Boolean): Caps = when {
        !cellular && portrait -> Caps(640, 480, 30, WIFI_PORTRAIT_BPS)
        !cellular -> Caps(1280, 720, 30, WIFI_LANDSCAPE_BPS)
        portrait -> Caps(640, 480, 24, CELL_PORTRAIT_BPS)
        else -> Caps(960, 540, 24, CELL_LANDSCAPE_BPS)
    }

    /** True when the active network is mobile data (and not also Wi-Fi/Ethernet, e.g. a VPN over Wi-Fi). */
    @JvmStatic
    fun isCellular(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /**
     * Sets cap, fps and degradation preference on every video sender of [pc]. Call after the sender exists and
     * again after each local/remote description (setParameters state can be reset by renegotiation).
     * MAINTAIN_FRAMERATE: under pressure the encoder lowers resolution, it does not stall the frames.
     */
    @JvmStatic
    fun apply(pc: PeerConnection, maxBitrateBps: Int, fps: Int) {
        for (sender in pc.senders) {
            if (sender.track()?.kind() != "video") continue
            applyTo(sender, maxBitrateBps, fps)
        }
    }

    private fun applyTo(sender: RtpSender, maxBitrateBps: Int, fps: Int) {
        val p: RtpParameters = sender.parameters
        if (p.encodings.isEmpty()) return
        for (e in p.encodings) {
            e.maxBitrateBps = maxBitrateBps
            e.maxFramerate = fps
        }
        p.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
        sender.parameters = p
    }
}
