package dev.pocketrag.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pocketrag.BuildConfig
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.asRequestBody
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

@Singleton
class Repository @Inject constructor(@ApplicationContext private val context: Context, override val history: History) : PocketData {
    private val preferences = context.getSharedPreferences("pocketrag", Context.MODE_PRIVATE)
    private val storedSettings = MutableStateFlow(
        Settings(preferences.getString("url", if (BuildConfig.DEBUG) "http://10.0.2.2:8000/" else "")!!,
            preferences.getString("token", "")!!, preferences.getString("theme", "System")!!)
    )
    override val settings = storedSettings.asStateFlow()
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(85, TimeUnit.SECONDS).writeTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()

    override fun validate(settings: Settings): Settings {
        val url = settings.url.trim().toHttpUrl()
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
            "Use a backend URL without credentials, query or fragment."
        }
        require(BuildConfig.DEBUG || url.isHttps) { "An HTTPS backend is required." }
        return settings.copy(url = url.toString().trimEnd('/') + "/", token = settings.token.trim())
    }

    override fun save(settings: Settings) {
        preferences.edit().putString("url", settings.url).putString("token", settings.token)
            .putString("theme", settings.theme).apply()
        storedSettings.value = settings
    }

    override fun remote(settings: Settings): Remote {
        require(settings.url.isNotBlank()) { "Set a backend address in Settings." }
        val config = validate(settings)
        val client = http.newBuilder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder()
                .header("Authorization", "Bearer ${config.token}").build())
        }.build()
        return Retrofit.Builder().baseUrl(config.url).client(client)
            .addConverterFactory(GsonConverterFactory.create()).build().create(Remote::class.java)
    }

    override suspend fun upload(uri: Uri, api: Remote): Document = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: error("Could not read the selected filename.")
        val file = kotlin.io.path.createTempFile(context.cacheDir.toPath(), "upload_", ".tmp").toFile()
        try {
            resolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var size = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        size += n
                        require(size <= 20L * 1024 * 1024) { "Files may be up to 20 MiB." }
                        output.write(buffer, 0, n)
                    }
                }
            } ?: error("Could not open the selected file.")
            api.upload(MultipartBody.Part.createFormData("file", name,
                file.asRequestBody("application/octet-stream".toMediaType())))
        } finally {
            file.delete()
        }
    }
}
