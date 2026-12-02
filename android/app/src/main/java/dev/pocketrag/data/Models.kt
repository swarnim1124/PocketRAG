package dev.pocketrag.data

import com.google.gson.annotations.SerializedName

data class Document(
    val id: String,
    val name: String,
    @SerializedName("file_type") val type: String,
    val size: Long,
    @SerializedName("uploaded_at") val uploadedAt: String,
    val status: String,
    val progress: Int,
    val error: String?
)

data class Source(
    val id: Long,
    val name: String,
    val page: Int?,
    val excerpt: String
)
data class Answer(val answer: String, val sources: List<Source>, val found: Boolean)
data class Turn(val role: String, val text: String, val sources: List<Source> = emptyList(), val mode: String = "chat")
data class Selection(@SerializedName("document_ids") val ids: List<String>)
data class Question(
    val question: String,
    @SerializedName("document_ids") val ids: List<String>,
    val history: List<Turn> = emptyList()
)
data class Rename(val name: String)
data class Settings(val url: String, val token: String, val theme: String) {
    val scope: String get() = url.trimEnd('/') + "|" + java.security.MessageDigest
        .getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
}
