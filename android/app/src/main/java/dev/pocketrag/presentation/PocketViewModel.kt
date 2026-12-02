package dev.pocketrag.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketrag.data.*
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.json.JSONObject
import retrofit2.HttpException

data class ScreenState(
    val documents: List<Document> = emptyList(),
    val selected: Set<String> = emptySet(),
    val messages: List<Turn> = emptyList(),
    val conversation: String = UUID.randomUUID().toString(),
    val matches: List<Source>? = null,
    val busy: Boolean = false,
    val answering: Boolean = false,
    val notice: String? = null
)

internal fun requestHistory(turns: List<Turn>, regenerate: Boolean): List<Turn> =
    turns.dropLast(if (regenerate) 2 else 0).takeLast(12).map {
        it.copy(text = it.text.take(12000), sources = emptyList())
    }

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PocketViewModel @Inject constructor(private val repository: PocketData) : ViewModel() {
    val settings = repository.settings
    private val mutable = MutableStateFlow(ScreenState())
    val state = mutable.asStateFlow()
    val conversations = settings.map { it.scope }.distinctUntilChanged()
        .flatMapLatest { repository.history.observe(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val gson = Gson()
    private val turnsType = object : TypeToken<List<Turn>>() {}.type
    private val idsType = object : TypeToken<Set<String>>() {}.type

    init {
        viewModelScope.launch {
            settings.map { it.scope }.distinctUntilChanged().collectLatest {
                while (true) {
                    val config = settings.value
                    if (config.url.isNotBlank() && config.token.isNotBlank()) {
                        try {
                            refresh(config)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // The user can retry explicitly to see the connection error.
                        }
                    }
                    delay(if (state.value.documents.any { it.status in setOf("queued", "processing") })
                        1500 else 7000)
                }
            }
        }
    }

    private suspend fun refresh(config: Settings = settings.value) {
        val documents = repository.remote(config).documents()
        if (config.scope == settings.value.scope) {
            mutable.update { it.copy(documents = documents) }
        }
    }

    private fun run(answering: Boolean = false, action: suspend () -> Unit) {
        if (state.value.busy || state.value.answering) return
        mutable.update { it.copy(busy = !answering, answering = answering, notice = null) }
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when (e) {
                    is HttpException -> kotlin.runCatching {
                        JSONObject(e.response()?.errorBody()?.string().orEmpty()).getString("detail")
                    }.getOrDefault("Backend returned HTTP ${e.code()}.")
                    is java.io.IOException -> "Could not reach the backend. Check the address and retry."
                    else -> e.message ?: "The operation failed. Please retry."
                }
                mutable.update { it.copy(notice = message) }
            } finally {
                mutable.update { it.copy(busy = false, answering = false) }
            }
        }
    }

    fun dismiss() = mutable.update { it.copy(notice = null) }
    fun refreshNow() = run { refresh() }
    fun upload(uris: List<Uri>) = run {
        val api = repository.remote()
        try {
            for (uri in uris) repository.upload(uri, api)
        } finally {
            refresh()
        }
    }
    fun rename(id: String, name: String) = run { repository.remote().rename(id, Rename(name)); refresh() }
    fun delete(id: String) = run {
        val response = repository.remote().delete(id)
        if (!response.isSuccessful) throw HttpException(response)
        mutable.update { it.copy(selected = it.selected - id) }
        refresh()
    }

    fun toggle(id: String) {
        if (state.value.messages.isNotEmpty() || state.value.answering) return
        mutable.update { it.copy(selected = if (id in it.selected) it.selected - id else it.selected + id) }
    }

    fun newChat(ids: Set<String> = state.value.selected) {
        if (state.value.answering) return
        val ready = state.value.documents.filter { it.status == "ready" }.map { it.id }.toSet()
        mutable.update { it.copy(conversation = UUID.randomUUID().toString(),
            messages = emptyList(), selected = ids.intersect(ready)) }
    }

    fun open(conversation: Conversation) {
        if (state.value.answering || conversation.scope != settings.value.scope) return
        mutable.update { it.copy(conversation = conversation.id,
            selected = gson.fromJson(conversation.selected, idsType),
            messages = gson.fromJson(conversation.messages, turnsType)) }
    }

    fun remove(item: Conversation) = run {
        repository.history.delete(item)
        if (state.value.conversation == item.id) newChat()
    }
    fun clearHistory() = run { repository.history.clear(); newChat(emptySet()) }
    fun setTheme(theme: String) = repository.save(settings.value.copy(theme = theme))

    fun connect(url: String, token: String) = run {
        val config = repository.validate(settings.value.copy(url = url, token = token))
        val api = repository.remote(config)
        api.health()
        val docs = api.documents()
        val changed = settings.value.scope != config.scope
        repository.save(config.copy(theme = settings.value.theme))
        mutable.update { if (changed) ScreenState(documents = docs, notice = "Backend connected")
            else it.copy(documents = docs, notice = "Backend connected") }
    }

    fun search(text: String) = run {
        val rows = repository.remote().search(Question(text.trim(), emptyList()))
        mutable.update { it.copy(matches = rows) }
    }
    fun clearSearch() = mutable.update { it.copy(matches = null) }

    fun ask(text: String, mode: String = "chat", regenerate: Boolean = false) = run(answering = true) {
        val before = state.value
        val ids = before.selected.toList()
        require(ids.isNotEmpty()) { "Select at least one ready document in the library." }
        val input = text.trim()
        require(input.isNotEmpty() && input.length <= 4000) { "Enter a question of up to 4,000 characters." }
        val old = if (regenerate) before.messages.dropLast(2) else before.messages
        val user = Turn("user", input, mode = mode)
        // Publish the pending turn immediately and restore the previous state on failure.
        mutable.update { it.copy(messages = old + user) }
        try {
            val api = repository.remote()
            val answer = when (mode) {
                "summary" -> api.summarize(Selection(ids))
                "notes" -> api.notes(Selection(ids))
                "quiz" -> api.quiz(Selection(ids))
                else -> api.chat(Question(input, ids, requestHistory(before.messages, regenerate)))
            }
            val turns = old + user + Turn("assistant", answer.answer, answer.sources)
            repository.history.save(Conversation(before.conversation, settings.value.scope,
                turns.first().text.take(70), gson.toJson(ids), gson.toJson(turns), System.currentTimeMillis()))
            mutable.update { it.copy(messages = turns) }
        } catch (e: Exception) {
            mutable.update { it.copy(messages = before.messages) }
            throw e
        }
    }
}
