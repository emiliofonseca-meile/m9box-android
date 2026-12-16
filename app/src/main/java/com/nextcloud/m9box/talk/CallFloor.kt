/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * O piso do toque de chamada: se entregar o push ao Conversas falhar por qualquer motivo, a chamada ainda vira a
 * notificacao nativa de ligacao (CallStyle, categoria call, toque insistente, tela cheia onde o Android deixa,
 * Atender/Recusar), montada so com o push e uma busca da sala com prazo curto, sem depender do grafo do Talk.
 * Nunca a notificacao generica do app de arquivos.
 */
package com.nextcloud.m9box.talk

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.google.gson.JsonParser
import com.nextcloud.talk.activities.CallActivity
import com.nextcloud.talk.callnotification.CallNotificationActivity
import com.nextcloud.talk.m9.M9Account
import com.nextcloud.talk.m9.M9Diag
import com.nextcloud.talk.m9.TalkAccountBridge
import com.nextcloud.talk.receivers.DeclineCallReceiver
import com.nextcloud.talk.utils.NotificationUtils
import com.nextcloud.talk.utils.bundle.BundleKeys
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object CallFloor {
    private const val TAG = "M9BoxCallFloor"
    private const val ROOM_TIMEOUT_MS = 4000L

    /** Busca da sala no toque direto do push: curta, o processo só fica garantido acordado por poucos segundos. */
    const val PUSH_ROOM_TIMEOUT_MS = 3000L

    /** Extra do toque com o token da sala: junto com o id (nid) identifica a chamada. */
    const val EXTRA_CALL_TOKEN = "m9_call_token"
    private const val RING_TIMEOUT_MS = 90_000L
    private const val ONE_TO_ONE = 1
    private const val IN_CALL_WITH_VIDEO = 4

    /** O que o push traz da chamada (JSON decifrado). */
    data class Push(val token: String, val subject: String, val nid: Int)

    class Room(val displayName: String?, val oneToOne: Boolean, val callFlag: Int)

    @JvmStatic
    fun parse(rawJson: String): Push? = runCatching {
        val o = JsonParser.parseString(rawJson).asJsonObject
        val nid = o.get("nid")?.asLong?.toInt() ?: (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        Push(o.get("id").asString, o.get("subject")?.asString.orEmpty(), nid)
    }.getOrNull()

    /** A sala, com prazo curto; null se o servidor nao respondeu (o toque sai sem ela). */
    @JvmStatic
    fun fetchRoom(context: Context, account: M9Account, token: String, timeoutMs: Long = ROOM_TIMEOUT_MS): Room? = runCatching {
        val client = OkHttpClient.Builder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        val request = Request.Builder()
            .url("${account.normalizedBaseUrl}/ocs/v2.php/apps/spreed/api/v4/room/$token?format=json")
            .header("OCS-APIRequest", "true")
            .header("Authorization", Credentials.basic(account.loginName, account.password))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val data = JsonParser.parseString(response.body!!.string()).asJsonObject
                .getAsJsonObject("ocs").getAsJsonObject("data")
            Room(
                data.get("displayName")?.asString?.takeIf { it.isNotBlank() },
                data.get("type")?.asInt == ONE_TO_ONE,
                data.get("callFlag")?.asInt ?: 0
            )
        }
    }.onFailure { M9Diag.log(context, TAG, "floor: room fetch failed", it) }.getOrNull()

    /**
     * O toque dessa chamada (notificação [nid] do servidor, sala [token]) já está na tela? O nid sozinho não basta:
     * é um contador de cada servidor, e uma conta de outro servidor pode ter o mesmo.
     */
    @JvmStatic
    fun isRinging(context: Context, nid: Int, token: String): Boolean =
        context.getSystemService(NotificationManager::class.java).activeNotifications.any {
            it.id == nid && it.notification.category == Notification.CATEGORY_CALL &&
                it.notification.extras?.getString(EXTRA_CALL_TOKEN) == token
        }

    /** Mostra o toque. Devolve false se nada foi mostrado (o motivo fica no log persistido do build de teste). */
    @JvmStatic
    @JvmOverloads
    fun show(context: Context, account: M9Account, rawJson: String, roomTimeoutMs: Long = ROOM_TIMEOUT_MS): Boolean {
        val push = parse(rawJson) ?: return false.also { M9Diag.log(context, TAG, "floor: push without a room token") }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            M9Diag.log(context, TAG, "floor: notifications not allowed")
            return false
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        val room = fetchRoom(context, account, push.token, roomTimeoutMs)
        val name = room?.displayName ?: push.subject
        val isVideo = room != null && (room.callFlag and IN_CALL_WITH_VIDEO) != 0
        ensureChannel(context, nm)

        fun screen(target: Class<*>, voiceOnly: Boolean, code: Int): PendingIntent = PendingIntent.getActivity(
            context,
            push.nid + code,
            Intent(context, CallFloorActivity::class.java)
                .putExtra(CallFloorActivity.EXTRA_TARGET, target.name)
                .putExtra(CallFloorActivity.EXTRA_ACCOUNT, account.accountName)
                .putExtra(BundleKeys.KEY_ROOM_TOKEN, push.token)
                .putExtra(BundleKeys.KEY_NOTIFICATION_TIMESTAMP, push.nid)
                .putExtra(BundleKeys.KEY_CONVERSATION_DISPLAY_NAME, name)
                .putExtra(BundleKeys.KEY_ROOM_ONE_TO_ONE, room?.oneToOne == true)
                .putExtra(BundleKeys.KEY_CALL_FLAG, room?.callFlag ?: 0)
                .putExtra(BundleKeys.KEY_CALL_VOICE_ONLY, voiceOnly)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val answer = screen(CallActivity::class.java, voiceOnly = !isVideo, code = 1)
        val ringScreen = screen(CallNotificationActivity::class.java, voiceOnly = false, code = 2)
        val decline = PendingIntent.getBroadcast(
            context,
            push.nid + 3,
            Intent(context, DeclineCallReceiver::class.java).putExtra(BundleKeys.KEY_NOTIFICATION_TIMESTAMP, push.nid),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val caller = Person.Builder().setName(name).setImportant(true).build()
        val notification = NotificationCompat.Builder(context, NotificationUtils.NotificationChannels.NOTIFICATION_CHANNEL_CALLS_V4.name)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setSmallIcon(com.nextcloud.talk.R.drawable.ic_call_black_24dp)
            .setContentTitle(name)
            .setShowWhen(true)
            .setAutoCancel(false)
            .setOngoing(true)
            .setTimeoutAfter(RING_TIMEOUT_MS) // a ring nobody answered or ended never stays
            .setContentIntent(ringScreen)
            .setFullScreenIntent(ringScreen, true)
            .addExtras(
                Bundle().apply {
                    putString(ConversasPush.EXTRA_ACCOUNT, account.accountName)
                    putString(EXTRA_CALL_TOKEN, push.token)
                }
            )
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, decline, answer).setIsVideo(isVideo))
            .build()
        notification.flags = notification.flags or Notification.FLAG_INSISTENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !nm.canUseFullScreenIntent()) {
            M9Diag.log(context, TAG, "floor: full-screen intent not allowed, heads-up only")
        }
        nm.notify(push.nid, notification)
        M9Diag.log(context, TAG, "floor: native call ring shown (room fetched: ${room != null})")
        return true
    }

    private val CHANNEL = NotificationUtils.NotificationChannels.NOTIFICATION_CHANNEL_CALLS_V4.name

    /** O canal normalmente ja existe (criado pelo Talk); sem ele (primeiro push, Talk nunca montado) nasce igual. */
    private fun ensureChannel(context: Context, nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val channel = NotificationChannel(
            CHANNEL,
            context.getString(com.nextcloud.talk.R.string.nc_notification_channel_calls),
            NotificationManager.IMPORTANCE_HIGH
        )
        channel.description = context.getString(com.nextcloud.talk.R.string.nc_notification_channel_calls_description)
        channel.setSound(
            Settings.System.DEFAULT_RINGTONE_URI,
            AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_REQUEST)
                .build()
        )
        nm.createNotificationChannel(channel)
    }
}

/**
 * Alvo do Atender (e do toque na notificacao) do piso: sem tela. Monta o usuario do Talk da conta (o piso nao
 * depende dele para tocar) e abre a tela de chamada, ja entrando na chamada, mesmo em processo frio.
 */
class CallFloorActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source = intent
        Thread {
            runCatching {
                val accountName = source.getStringExtra(EXTRA_ACCOUNT)!!
                val account = ConversasNative.m9Account(this, accountName)!!
                val user = TalkAccountBridge().userForPush(account, create = true)!!
                val extras = Bundle(source.extras).apply {
                    remove(EXTRA_ACCOUNT)
                    remove(EXTRA_TARGET)
                    putLong(BundleKeys.KEY_INTERNAL_USER_ID, user.id!!)
                    putBoolean(BundleKeys.KEY_FROM_NOTIFICATION_START_CALL, true)
                    putString(BundleKeys.KEY_CONVERSATION_NAME, getString(BundleKeys.KEY_CONVERSATION_DISPLAY_NAME))
                    putBoolean(BundleKeys.KEY_PARTICIPANT_PERMISSION_CAN_PUBLISH_AUDIO, true)
                    putBoolean(BundleKeys.KEY_PARTICIPANT_PERMISSION_CAN_PUBLISH_VIDEO, true)
                }
                startActivity(Intent(this, Class.forName(source.getStringExtra(EXTRA_TARGET)!!)).putExtras(extras))
            }.onFailure { M9Diag.log(this, "M9BoxCallFloor", "floor: opening the call screen failed", it) }
            runOnUiThread { finish() }
        }.start()
    }

    companion object {
        const val EXTRA_TARGET = "m9_floor_target"
        const val EXTRA_ACCOUNT = "m9_floor_account"
    }
}
