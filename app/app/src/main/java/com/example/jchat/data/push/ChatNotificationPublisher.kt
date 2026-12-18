package com.example.jchat.data.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.LocusIdCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.example.jchat.JChatApplication
import com.example.jchat.MainActivity
import com.example.jchat.R
import com.example.jchat.data.local.LocalConversation
import com.example.jchat.data.local.LocalMessage
import com.example.jchat.data.local.MessageEncryptionMode
import com.example.jchat.data.local.SqlCipherChatStore

object ChatNotificationPublisher {
    const val CHANNEL_ID = "jchat_messages"
    private const val SUMMARY_ID = 1
    private const val CONVERSATION_NOTIFICATION_ID = 2
    private const val EXTRA_CONVERSATION_ID = "jchat.extra.conversation_id"
    private const val EXTRA_MESSAGE_ID = "jchat.extra.message_id"

    fun showPending(
        context: Context,
        store: SqlCipherChatStore,
        serverOrigin: String,
        accountId: String?,
        conversationId: String?
    ) {
        if (accountId.isNullOrBlank()) {
            NotificationDiagnosticStore.record(
                context,
                "PENDING_NOTIFICATION",
                "BLOCKED",
                "No hay una cuenta activa para asociar el push."
            )
            return
        }
        if (conversationId.isNullOrBlank()) {
            NotificationDiagnosticStore.record(
                context,
                "PENDING_NOTIFICATION",
                "BLOCKED",
                "El push no incluyó el identificador de conversación."
            )
            return
        }
        val conversation = store.conversations(accountId).firstOrNull { it.id == conversationId }
        if (conversation == null) {
            NotificationDiagnosticStore.record(
                context,
                "PENDING_NOTIFICATION",
                "BLOCKED",
                "La conversación del push no existe en el almacenamiento local."
            )
            return
        }
        publish(context, store, serverOrigin, accountId, conversation, emptyList())
    }

    fun showRecovered(
        context: Context,
        store: SqlCipherChatStore,
        serverOrigin: String,
        accountId: String,
        conversationId: String,
        allowWhileForeground: Boolean = false
    ) {
        val conversation = store.conversations(accountId).firstOrNull { it.id == conversationId }
        if (conversation == null) {
            NotificationDiagnosticStore.record(
                context,
                "RECOVERED_NOTIFICATION",
                "BLOCKED",
                "No se encontró la conversación local del mensaje recuperado."
            )
            return
        }
        val incomingUnread = store.messages(conversationId, accountId)
            .filter { !it.isMine && it.readAt == null }
            .takeLast(MAX_STYLE_MESSAGES)
        if (incomingUnread.isEmpty()) {
            NotificationDiagnosticStore.record(
                context,
                "RECOVERED_NOTIFICATION",
                "SKIPPED",
                "No quedan mensajes entrantes sin leer para notificar."
            )
            cancelConversation(context, serverOrigin, accountId, conversationId)
            updateSummary(context, store, serverOrigin, accountId)
            return
        }
        publish(
            context,
            store,
            serverOrigin,
            accountId,
            conversation,
            incomingUnread,
            allowWhileForeground
        )
    }

    fun refreshConversation(
        context: Context,
        store: SqlCipherChatStore,
        serverOrigin: String,
        accountId: String,
        conversationId: String
    ) {
        val conversation = store.conversations(accountId).firstOrNull { it.id == conversationId }
        if (conversation == null || !conversation.notificationsEnabled ||
            conversation.unreadCount == 0 ||
            (context.applicationContext as? JChatApplication)?.isForeground == true
        ) {
            cancelConversation(context, serverOrigin, accountId, conversationId)
            updateSummary(context, store, serverOrigin, accountId)
            return
        }
        showRecovered(context, store, serverOrigin, accountId, conversationId)
    }

    private fun publish(
        context: Context,
        store: SqlCipherChatStore,
        serverOrigin: String,
        accountId: String,
        conversation: LocalConversation,
        messages: List<LocalMessage>,
        allowWhileForeground: Boolean = false
    ) {
        val manager = NotificationManagerCompat.from(context)
        val tag = conversationTag(serverOrigin, accountId, conversation.id)
        val locusId = tag
        val blockedReason = when {
            !conversation.notificationsEnabled ->
                "Las notificaciones están desactivadas para esta conversación."
            !canNotify(context) ->
                "Android no concedió el permiso POST_NOTIFICATIONS."
            !manager.areNotificationsEnabled() ->
                "Las notificaciones de JChat están desactivadas en Android."
            !allowWhileForeground &&
                (context.applicationContext as? JChatApplication)?.isForeground == true ->
                "La app está visible; el comportamiento actual omite avisos en primer plano."
            else -> null
        }
        if (blockedReason != null) {
            NotificationDiagnosticStore.record(
                context,
                "NOTIFICATION_PUBLISH",
                "BLOCKED",
                blockedReason
            )
            manager.cancel(tag, CONVERSATION_NOTIFICATION_ID)
            updateSummary(context, store, serverOrigin, accountId)
            return
        }
        createChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = context.getSystemService(NotificationManager::class.java)
                ?.getNotificationChannel(CHANNEL_ID)
            if (channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE) {
                NotificationDiagnosticStore.record(
                    context,
                    "NOTIFICATION_PUBLISH",
                    "BLOCKED",
                    "El canal Mensajes no existe o está bloqueado en los ajustes de Android."
                )
                return
            }
        }

        val me = Person.Builder()
            .setName("JChat")
            .setKey("jchat")
            .setImportant(true)
            .build()
        val defaultSender = Person.Builder()
            .setName(if (conversation.group) "Miembro del grupo" else conversation.title)
            .setImportant(true)
            .build()
        val style = NotificationCompat.MessagingStyle(me)
            .setConversationTitle(if (conversation.group) conversation.title else null)
            .setGroupConversation(conversation.group)
        val shownMessages = messages.takeLast(MAX_STYLE_MESSAGES)
        shownMessages.forEach { message ->
            val text = if (
                conversation.e2eeEnabled || message.encryptionMode == MessageEncryptionMode.E2EE
            ) {
                GENERIC_MESSAGE
            } else if (message.plaintext == com.example.jchat.data.local.ChatMessagePayload.IMAGE_PLACEHOLDER) {
                "Imagen"
            } else if (message.plaintext == com.example.jchat.data.local.ChatMessagePayload.STICKER_PLACEHOLDER) {
                "Sticker"
            } else {
                message.plaintext.take(MAX_MESSAGE_LENGTH).ifBlank { GENERIC_MESSAGE }
            }
            val sender = if (conversation.group) {
                store.senderDisplayName(conversation.id, message.senderIdentityRef)
                    ?.let { Person.Builder().setName(it).setImportant(true).build() }
                    ?: defaultSender
            } else {
                defaultSender
            }
            style.addMessage(text, message.createdAt, sender)
        }
        if (shownMessages.isEmpty()) {
            style.addMessage(GENERIC_MESSAGE, System.currentTimeMillis(), defaultSender)
        }

        val messageId = shownMessages.lastOrNull()?.id
        val shortcutId = publishConversationShortcut(
            context,
            conversation,
            defaultSender,
            serverOrigin,
            accountId
        )
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_CONVERSATION_ID, conversation.id)
            putExtra(EXTRA_MESSAGE_ID, messageId)
            data = conversationUri(serverOrigin, accountId, conversation.id)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val unreadCount = conversation.unreadCount.coerceAtLeast(shownMessages.size)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_jchat)
            .setContentTitle(conversation.title)
            .setContentText(
                shownMessages.lastOrNull()?.let {
                    messagePreview(it, conversation.e2eeEnabled)
                } ?: GENERIC_MESSAGE
            )
            .setStyle(style)
            .setNumber(unreadCount)
            .setGroup(groupKey(serverOrigin, accountId))
            .setShortcutId(shortcutId)
            .setLocusId(LocusIdCompat(locusId))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        try {
            manager.notify(tag, CONVERSATION_NOTIFICATION_ID, notification)
            NotificationDiagnosticStore.record(
                context,
                "NOTIFICATION_PUBLISH",
                "POSTED",
                "Android aceptó la solicitud de publicar la notificación de conversación."
            )
        } catch (exception: RuntimeException) {
            NotificationDiagnosticStore.record(
                context,
                "NOTIFICATION_PUBLISH",
                "ERROR",
                "Falló NotificationManager: ${exception.javaClass.simpleName}."
            )
            throw exception
        }
        updateSummary(context, store, serverOrigin, accountId)
    }

    private fun updateSummary(
        context: Context,
        store: SqlCipherChatStore,
        serverOrigin: String,
        accountId: String
    ) {
        val manager = NotificationManagerCompat.from(context)
        val tag = summaryTag(serverOrigin, accountId)
        val active = store.conversations(accountId)
            .filter { it.notificationsEnabled && it.unreadCount > 0 }
        val totalMessages = active.sumOf { it.unreadCount }
        if (totalMessages == 0 || !canNotify(context)) {
            manager.cancel(tag, SUMMARY_ID)
            return
        }
        createChannel(context)
        val summary = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_jchat)
            .setContentTitle("JChat")
            .setContentText("$totalMessages mensajes de ${active.size} chats")
            .setStyle(
                NotificationCompat.InboxStyle()
                    .setSummaryText("${active.size} conversaciones")
                    .also { style ->
                        active.take(MAX_SUMMARY_LINES).forEach { conversation ->
                            val latestIncoming = store.messages(conversation.id, accountId)
                                .lastOrNull { !it.isMine && it.readAt == null }
                            val preview = latestIncoming?.let {
                                messagePreview(it, conversation.e2eeEnabled)
                            } ?: GENERIC_MESSAGE
                            style.addLine("${conversation.title}: $preview")
                        }
                    }
            )
            .setGroup(groupKey(serverOrigin, accountId))
            .setGroupSummary(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            .setNumber(totalMessages)
            .setAutoCancel(true)
            .build()
        manager.notify(tag, SUMMARY_ID, summary)
    }

    private fun publishConversationShortcut(
        context: Context,
        conversation: LocalConversation,
        person: Person,
        serverOrigin: String,
        accountId: String
    ): String {
        val locusId = conversationTag(serverOrigin, accountId, conversation.id)
        val scope = "$serverOrigin\n$accountId\n${conversation.id}"
        val encodedScope = java.util.Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(scope.toByteArray(Charsets.UTF_8))
        val id = "jchat.conversation.$encodedScope"
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_CONVERSATION_ID, conversation.id)
            data = conversationUri(serverOrigin, accountId, conversation.id)
        }
        val shortcut = ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(conversation.title.take(MAX_SHORTCUT_LABEL_LENGTH))
            .setLongLabel(conversation.title)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(intent)
            .setLongLived(true)
            .setLocusId(LocusIdCompat(locusId))
            .also { if (!conversation.group) it.setPerson(person) }
            .build()
        ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
        return id
    }

    private fun cancelConversation(
        context: Context,
        serverOrigin: String,
        accountId: String,
        conversationId: String
    ) {
        NotificationManagerCompat.from(context).cancel(
            conversationTag(serverOrigin, accountId, conversationId),
            CONVERSATION_NOTIFICATION_ID
        )
    }

    private fun conversationTag(serverOrigin: String, accountId: String, conversationId: String) =
        "jchat:$serverOrigin:$accountId:$conversationId"

    private fun summaryTag(serverOrigin: String, accountId: String) =
        "jchat:summary:$serverOrigin:$accountId"

    private fun groupKey(serverOrigin: String, accountId: String) =
        "jchat.messages:$serverOrigin:$accountId"

    private fun conversationUri(serverOrigin: String, accountId: String, conversationId: String) =
        Uri.Builder()
            .scheme("jchat")
            .authority("conversation")
            .appendPath(serverOrigin)
            .appendPath(accountId)
            .appendPath(conversationId)
            .build()

    private fun messagePreview(message: LocalMessage, conversationUsesE2ee: Boolean): String =
        if (conversationUsesE2ee || message.encryptionMode == MessageEncryptionMode.E2EE) {
            GENERIC_MESSAGE
        } else if (message.plaintext == com.example.jchat.data.local.ChatMessagePayload.IMAGE_PLACEHOLDER) {
            "Imagen"
        } else if (message.plaintext == com.example.jchat.data.local.ChatMessagePayload.STICKER_PLACEHOLDER) {
            "Sticker"
        } else {
            message.plaintext.take(MAX_MESSAGE_LENGTH).ifBlank { GENERIC_MESSAGE }
        }

    private fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    private fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Mensajes",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Avisos de mensajes nuevos"
        }
        context.getSystemService(NotificationManager::class.java)
            ?.createNotificationChannel(channel)
    }

    private const val GENERIC_MESSAGE = "Tienes un nuevo mensaje"
    private const val MAX_MESSAGE_LENGTH = 500
    private const val MAX_STYLE_MESSAGES = 10
    private const val MAX_SUMMARY_LINES = 5
    private const val MAX_SHORTCUT_LABEL_LENGTH = 25
}
