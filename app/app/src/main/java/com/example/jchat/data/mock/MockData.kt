package com.example.jchat.data.mock

data class ChatPreview(
    val id: String, val name: String, val initials: String, val message: String,
    val time: String, val unread: Int = 0, val online: Boolean = false,
    val pinned: Boolean = false, val group: Boolean = false, val sentByMe: Boolean = false,
    val status: String = "read", val color: Long = 0xFFD1F2E8,
)

data class Contact(val id: String, val name: String, val initials: String, val status: String, val online: Boolean, val color: Long)
data class CallLog(val name: String, val initials: String, val detail: String, val time: String, val missed: Boolean = false, val video: Boolean = false)
data class ChatMessage(val id: String, val text: String, val time: String, val mine: Boolean, val kind: String = "text", val reply: String? = null)

object MockData {
    val chats = listOf(
        ChatPreview("maya", "Maya Torres", "MT", "¿Te parece si lo vemos mañana?", "10:42", 2, true, true, sentByMe = false, color = 0xFFE8D9CF),
        ChatPreview("design", "Equipo de diseño", "ED", "Lucía: ya subí las propuestas ✨", "09:58", 4, group = true, pinned = true, color = 0xFFD8E3F4),
        ChatPreview("diego", "Diego Ramírez", "DR", "La foto quedó increíble", "09:21", online = true, sentByMe = true, color = 0xFFE8D9F0),
        ChatPreview("family", "Familia ❤️", "F", "Mamá: Nos vemos el domingo", "Ayer", 1, group = true, color = 0xFFF3E1BD),
        ChatPreview("sofia", "Sofía Paredes", "SP", "Te mandé el documento", "Ayer", sentByMe = true, status = "delivered", color = 0xFFD4E8D8),
        ChatPreview("alex", "Alex Chen", "AC", "Nota de voz · 0:18", "Lun", online = true, color = 0xFFE7E1CB),
        ChatPreview("jchat", "Novedades de JChat", "J", "Tu espacio, a tu manera.", "Dom", color = 0xFFCDEBE2),
    )
    val contacts = listOf(
        Contact("maya", "Maya Torres", "MT", "Disponible", true, 0xFFE8D9CF),
        Contact("diego", "Diego Ramírez", "DR", "En una reunión", true, 0xFFE8D9F0),
        Contact("sofia", "Sofía Paredes", "SP", "En el trabajo", false, 0xFFD4E8D8),
        Contact("alex", "Alex Chen", "AC", "Disponible", true, 0xFFE7E1CB),
        Contact("lucia", "Lucía Herrera", "LH", "Hace 20 min", false, 0xFFD8E3F4),
        Contact("mateo", "Mateo Salas", "MS", "Hace 2 horas", false, 0xFFF3E1BD),
    )
    val calls = listOf(
        CallLog("Maya Torres", "MT", "Entrante · voz · 4 min", "10:18", video = false),
        CallLog("Diego Ramírez", "DR", "Saliente · video · 12 min", "Ayer", video = true),
        CallLog("Sofía Paredes", "SP", "Llamada perdida", "Ayer, 18:42", missed = true),
        CallLog("Equipo de diseño", "ED", "Entrante · grupal · 28 min", "Lun", video = true),
        CallLog("Alex Chen", "AC", "Saliente · voz · 1 min", "Dom"),
    )
    val messages = listOf(
        ChatMessage("1", "¡Hola! ¿Cómo va todo?", "10:31", false),
        ChatMessage("2", "¡Muy bien! Terminando los últimos detalles del proyecto.", "10:33", true, reply = "¿Cómo va el diseño nuevo?"),
        ChatMessage("3", "¡Qué bien! Me encantó cómo quedó la propuesta 🙌", "10:36", false),
        ChatMessage("4", "Te comparto las fotos de ayer", "10:38", false, kind = "image"),
        ChatMessage("5", "¡Quedaron buenísimas! Las usamos para el lanzamiento.", "10:40", true),
        ChatMessage("6", "¿Te parece si lo vemos mañana?", "10:42", false),
    )
}
