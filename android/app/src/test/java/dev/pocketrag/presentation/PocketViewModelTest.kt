package dev.pocketrag.presentation

import android.net.Uri
import androidx.lifecycle.viewModelScope
import dev.pocketrag.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class PocketViewModelTest {
    @Test fun regenerationExcludesReplacedTurns() {
        val turns = listOf(Turn("user", "first"), Turn("assistant", "reply"),
            Turn("user", "second"), Turn("assistant", "replace me"))
        assertEquals(turns.take(2), requestHistory(turns, regenerate = true))
    }

    @Test fun requestHistoryRestrictsSizeAndOmitsExcerpts() {
        val turns = (1..15).map {
            Turn("assistant", "$it:" + "x".repeat(13000), listOf(Source(1, "reference", null, "excerpt")))
        }
        val history = requestHistory(turns, regenerate = false)
        assertEquals(12, history.size)
        assertTrue(history.first().text.startsWith("4:"))
        assertTrue(history.all { it.sources.isEmpty() && it.text.length == 12000 })
    }

    @Test fun questionUsesSelectedDocumentsAndPersistsConversation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val data = TestData()
        val vm = PocketViewModel(data)
        try {
            runCurrent()
            vm.newChat(setOf("guide", "missing"))
            vm.ask("When does it open?")
            runCurrent()
            assertEquals(listOf("guide"), data.questions.single().ids)
            assertEquals(listOf("user", "assistant"), vm.state.value.messages.map { it.role })
            assertEquals("When does it open?", data.saved.value.single().title)
            vm.ask("Is it open on Monday?")
            runCurrent()
            assertEquals(2, data.questions.last().history.size)
            vm.ask("Is it open on Monday?", regenerate = true)
            runCurrent()
            assertEquals(2, data.questions.last().history.size)
            assertEquals(4, vm.state.value.messages.size)
            assertEquals(1, data.saved.value.size)
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    private class TestData : PocketData {
        override val settings = MutableStateFlow(Settings("https://example.test", "test", "System"))
        val saved = MutableStateFlow<List<Conversation>>(emptyList())
        val questions = mutableListOf<Question>()
        override val history = object : History {
            override fun observe(scope: String) = saved
            override suspend fun save(item: Conversation) {
                saved.value = saved.value.filterNot { it.id == item.id } + item
            }
            override suspend fun delete(item: Conversation) { saved.value -= item }
            override suspend fun clear() { saved.value = emptyList() }
        }
        override fun validate(settings: Settings) = settings
        override fun save(settings: Settings) { this.settings.value = settings }
        override suspend fun upload(uri: Uri, api: Remote): Document = error("Unexpected upload")
        override fun remote(settings: Settings): Remote = object : Remote {
            override suspend fun health() = mapOf("status" to "ok")
            override suspend fun documents() = listOf(
                Document("guide", "Guide.txt", "txt", 42, "", "ready", 100, null)
            )
            override suspend fun chat(input: Question): Answer {
                questions += input
                return Answer("See the guide [1]", listOf(Source(1, "Guide.txt", null, "Guide text")), true)
            }
            override suspend fun upload(file: okhttp3.MultipartBody.Part): Document = error("Unexpected upload")
            override suspend fun rename(id: String, name: Rename): Document = error("Unexpected rename")
            override suspend fun delete(id: String): Response<Unit> = error("Unexpected delete")
            override suspend fun summarize(input: Selection): Answer = error("Unexpected summary")
            override suspend fun notes(input: Selection): Answer = error("Unexpected notes")
            override suspend fun quiz(input: Selection): Answer = error("Unexpected quiz")
            override suspend fun search(input: Question): List<Source> = error("Unexpected search")
        }
    }
}
