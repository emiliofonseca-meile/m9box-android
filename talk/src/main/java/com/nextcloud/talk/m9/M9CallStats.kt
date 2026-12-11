/*
 * M9 Box - Conversas
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.m9

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.nextcloud.talk.BuildConfig
import com.nextcloud.talk.R
import com.nextcloud.talk.application.NextcloudTalkApplication
import org.webrtc.PeerConnection
import org.webrtc.RTCStatsReport
import java.io.File

/**
 * M9: call test aid, DEBUG and callsTest builds only ([enabled]; the store build never starts it). Every 5 s logs,
 * per peer connection: bytes by kind, and for the video we send: bitrate, fps, resolution, qualityLimitationReason,
 * frames dropped, sender cap and degradation preference; plus candidate pair type, RTT, outgoing estimate and
 * packet loss. No address, name or session id goes to the log. Lines go to logcat (tag M9CallStats) and are
 * appended to files/m9-call-stats.log in the app's external files dir (adb pull works on a release-signed build
 * where run-as does not), capped at 512 KB.
 */
object M9CallStats {
    private const val TAG = "M9CallStats"
    private const val EVERY_MS = 5000L
    private const val MAX_FILE = 512 * 1024L
    private val handler = Handler(Looper.getMainLooper())

    @JvmStatic
    fun enabled(): Boolean = BuildConfig.DEBUG ||
        NextcloudTalkApplication.sharedApplication?.resources?.getBoolean(R.bool.m9_call_stats_enabled) == true

    /** Starts the periodic log for [pc]; [label] is a short tag ("pub" or "sub"). Returns the stop action. */
    @JvmStatic
    fun start(pc: PeerConnection, label: String): Runnable {
        var stopped = false
        var lastBytes = -1L
        var lastAt = 0L
        val prev = longArrayOf(-1L, -1L) // media-source frames, framesEncoded
        val tick = object : Runnable {
            override fun run() {
                if (stopped) return
                try {
                    val senderInfo = senderInfo(pc)
                    pc.getStats { r: RTCStatsReport ->
                        val now = System.currentTimeMillis()
                        val line = summarize(label, r, senderInfo, lastBytes, now - lastAt, prev)
                        lastBytes = line.second
                        lastAt = now
                        emit(line.first)
                    }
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

    private fun senderInfo(pc: PeerConnection): String {
        for (s in pc.senders) {
            if (s.track()?.kind() != "video") continue
            val p = s.parameters
            val e = p.encodings.firstOrNull() ?: return "enc[none]"
            return "enc[maxBps=${e.maxBitrateBps} maxFps=${e.maxFramerate} degr=${p.degradationPreference}]"
        }
        return ""
    }

    /** Pure on the report: returns the log line and the video bytes sent (for the next bitrate delta). */
    internal fun summarize(label: String, r: RTCStatsReport, senderInfo: String, prevBytes: Long, dtMs: Long, prev: LongArray = longArrayOf(-1L, -1L)): Pair<String, Long> {
        val s = r.statsMap
        val sums = HashMap<String, Long>()
        var v: Map<String, Any>? = null
        var loss = ""
        for (st in s.values) {
            val kind = st.members["kind"] as? String ?: continue
            when (st.type) {
                "inbound-rtp" -> sums.merge("in-$kind", num(st.members["bytesReceived"]) ?: 0L, Long::plus)
                "outbound-rtp" -> {
                    sums.merge("out-$kind", num(st.members["bytesSent"]) ?: 0L, Long::plus)
                    if (kind == "video") v = st.members
                }
                "remote-inbound-rtp" -> if (kind == "video") {
                    loss = " lossFrac=${st.members["fractionLost"]} lost=${st.members["packetsLost"]} " +
                        "jitter=${st.members["jitter"]}"
                }
            }
        }
        // framesDropped is not exposed on outbound-rtp here: dropped = captured (media-source) - encoded, per window
        val captured = s.values.firstOrNull { it.type == "media-source" && it.members["kind"] == "video" }
            ?.let { num(it.members["frames"]) }
        val encoded = v?.let { num(it["framesEncoded"]) }
        var dropped = "null"
        if (captured != null && encoded != null) {
            if (prev[0] >= 0 && captured >= prev[0] && encoded >= prev[1]) {
                dropped = ((captured - prev[0]) - (encoded - prev[1])).coerceAtLeast(0).toString()
            }
            prev[0] = captured
            prev[1] = encoded
        }
        var pair = "none"
        var rtt = ""
        var avail = ""
        for (st in s.values) {
            if (st.type == "candidate-pair" && st.members["state"] == "succeeded" &&
                (st.members["nominated"] == true || st.members["selected"] == true)
            ) {
                val l = (s[st.members["localCandidateId"] as? String]?.members?.get("candidateType")) ?: "?"
                val rm = (s[st.members["remoteCandidateId"] as? String]?.members?.get("candidateType")) ?: "?"
                pair = "local=$l remote=$rm"
                rtt = " rtt=${st.members["currentRoundTripTime"]}"
                avail = " availOut=${st.members["availableOutgoingBitrate"]}"
            }
        }
        val outVideo = sums["out-video"] ?: 0L
        val kbps = if (prevBytes >= 0 && dtMs > 0 && outVideo >= prevBytes) (outVideo - prevBytes) * 8 / dtMs else -1
        val video = v?.let {
            " | vOut ${it["frameWidth"]}x${it["frameHeight"]} fps=${it["framesPerSecond"]} kbps=$kbps " +
                "limit=${it["qualityLimitationReason"]} dropped=$dropped " +
                "encoded=${it["framesEncoded"]} $senderInfo"
        } ?: ""
        val line = "$label inAudio=${sums["in-audio"] ?: 0} inVideo=${sums["in-video"] ?: 0} " +
            "outAudio=${sums["out-audio"] ?: 0} outVideo=$outVideo pair[$pair]$rtt$avail$loss$video"
        return line to outVideo
    }

    private fun num(o: Any?): Long? = (o as? Number)?.toLong()

    private fun emit(line: String) {
        Log.i(TAG, line)
        try {
            val dir = NextcloudTalkApplication.sharedApplication?.getExternalFilesDir(null) ?: return
            val f = File(dir, "m9-call-stats.log")
            if (f.length() > MAX_FILE) f.writeText("")
            f.appendText("${System.currentTimeMillis()} $line\n")
        } catch (e: Exception) {
            // best effort, logcat still has the line
        }
    }
}
