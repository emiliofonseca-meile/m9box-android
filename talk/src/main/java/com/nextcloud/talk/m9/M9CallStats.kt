/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.os.Handler
import android.os.Looper
import android.util.Log
import org.webrtc.PeerConnection
import org.webrtc.RTCStatsReport

/**
 * M9: call test aid, DEBUG builds only (the caller checks BuildConfig.DEBUG). Every 5 s logs, per peer connection,
 * the bytes received and sent by kind (audio, video) and the type of the selected candidate pair (host, srflx,
 * relay). No address, name or session id goes to the log.
 */
object M9CallStats {
    private const val TAG = "M9CallStats"
    private const val EVERY_MS = 5000L
    private val handler = Handler(Looper.getMainLooper())

    /** Starts the periodic log for [pc]; [label] is a short tag ("pub" or "sub"). Returns the stop action. */
    @JvmStatic
    fun start(pc: PeerConnection, label: String): Runnable {
        var stopped = false
        val tick = object : Runnable {
            override fun run() {
                if (stopped) return
                try {
                    pc.getStats { r: RTCStatsReport -> log(label, r) }
                } catch (e: Exception) {
                    stopped = true
                    return
                }
                handler.postDelayed(this, EVERY_MS)
            }
        }
        handler.postDelayed(tick, EVERY_MS)
        return Runnable { stopped = true; handler.removeCallbacks(tick) }
    }

    private fun log(label: String, r: RTCStatsReport) {
        val s = r.statsMap
        val sums = HashMap<String, Long>()
        for (st in s.values) {
            val kind = st.members["kind"] as? String ?: continue
            when (st.type) {
                "inbound-rtp" -> sums.merge("in-$kind", (st.members["bytesReceived"] as? Number)?.toLong() ?: 0L, Long::plus)
                "outbound-rtp" -> sums.merge("out-$kind", (st.members["bytesSent"] as? Number)?.toLong() ?: 0L, Long::plus)
            }
        }
        var pair = "none"
        for (st in s.values) {
            if (st.type == "candidate-pair" && st.members["state"] == "succeeded" &&
                (st.members["nominated"] == true || st.members["selected"] == true)
            ) {
                val l = (s[st.members["localCandidateId"] as? String]?.members?.get("candidateType")) ?: "?"
                val rm = (s[st.members["remoteCandidateId"] as? String]?.members?.get("candidateType")) ?: "?"
                pair = "local=$l remote=$rm"
            }
        }
        Log.i(
            TAG,
            "$label inAudio=${sums["in-audio"] ?: 0} inVideo=${sums["in-video"] ?: 0} " +
                "outAudio=${sums["out-audio"] ?: 0} outVideo=${sums["out-video"] ?: 0} pair[$pair]"
        )
    }
}
