/*
 * M9 Box - Nextcloud client branded for M9 Box
 * SPDX-License-Identifier: AGPL-3.0-or-later OR GPL-2.0-only
 *
 * Chamada do Talk como ligação: notificação CallStyle com Atender e Recusar, canal próprio com toque e
 * vibração, e tela cheia (IncomingCallActivity) quando o Android deixa. Com a tela cheia negada
 * (Android 14+ sem a permissão), o canal de importância alta faz a notificação aparecer por cima.
 * O servidor encerra a chamada com um push "delete" do mesmo nid, que o NotificationWork cancela.
 */
package com.nextcloud.m9box.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import com.nextcloud.m9box.talk.ConversasPush
import com.nextcloud.m9box.talk.TalkActivity
import com.owncloud.android.R
import com.owncloud.android.lib.resources.notifications.models.Notification

object IncomingCall {
    const val CHANNEL = "M9_CALLS"
    const val EXTRA_NID = "nid"
    const val EXTRA_ACCOUNT = "account"
    const val EXTRA_JOIN_URL = "join_url"
    const val EXTRA_CALLER = "caller"
    private val VIBRATION = longArrayOf(0, 700, 500, 700, 500)

    fun callerName(n: Notification): String =
        n.subjectRichParameters?.get("user")?.name
            ?: n.subjectRichParameters?.get("call")?.name
            ?: n.subject.orEmpty()

    /** Tela cheia que o Android 14+ permite? Antes disso a permissão é automática. */
    fun canFullScreen(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    /** Intent de "Atender": abre a conversa já na chamada e tira a notificação. */
    fun answerIntent(context: Context, accountName: String, joinUrl: String, nid: Int): Intent =
        TalkActivity.intent(context, accountName, joinUrl)
            .putExtra(TalkActivity.EXTRA_CANCEL_NOTIFICATION, nid)

    /** [baseUrl]: endereço do Box da conta, para montar o link que entra na chamada. */
    fun show(context: Context, accountName: String, baseUrl: String, n: Notification) {
        val nid = n.getNotificationId()
        val joinUrl = CallPush.joinUrl(baseUrl, n.objectId) ?: return
        val caller = callerName(n)
        createChannel(context)

        val openCall = Intent(context, IncomingCallActivity::class.java)
            .putExtra(EXTRA_NID, nid)
            .putExtra(EXTRA_ACCOUNT, accountName)
            .putExtra(EXTRA_JOIN_URL, joinUrl)
            .putExtra(EXTRA_CALLER, caller)
        val full = PendingIntent.getActivity(context, nid, openCall, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val answer = PendingIntent.getActivity(
            context,
            nid,
            answerIntent(context, accountName, joinUrl, nid),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val decline = PendingIntent.getBroadcast(
            context,
            nid,
            Intent(context, CallDeclineReceiver::class.java).putExtra(EXTRA_NID, nid),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.notification_icon)
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    Person.Builder().setName(caller.ifEmpty { context.getString(R.string.call_unknown_caller) }).build(),
                    decline,
                    answer
                )
            )
            .setContentText(context.getString(R.string.call_incoming))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(false)
            .setTimeoutAfter(CallPush.TIMEOUT_MS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(full)
            .addExtras(android.os.Bundle().apply { putString(ConversasPush.EXTRA_ACCOUNT, accountName) })
            // sempre posto: o CallStyle exige; sem a permissão o Android só mostra a notificação por cima
            .setFullScreenIntent(full, true)
            .build()
            .also { it.flags = it.flags or android.app.Notification.FLAG_INSISTENT }
        NotificationManagerCompat.from(context).apply {
            if (areNotificationsEnabled()) notifyIfAllowed(nid, notification)
        }
    }

    @android.annotation.SuppressLint("MissingPermission") // areNotificationsEnabled() coberto acima
    private fun NotificationManagerCompat.notifyIfAllowed(nid: Int, n: android.app.Notification) = notify(nid, n)

    private fun createChannel(context: Context) {
        val ring = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val channel = NotificationChannel(CHANNEL, context.getString(R.string.call_channel_name), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.call_channel_description)
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), ring)
            enableVibration(true)
            vibrationPattern = VIBRATION
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            setBypassDnd(false)
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
}
