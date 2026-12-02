package dev.pocketrag.data

import okhttp3.MultipartBody
import retrofit2.http.*

interface Remote {
    @GET("health") suspend fun health(): Map<String, String>
    @GET("documents") suspend fun documents(): List<Document>
    @Multipart @POST("documents/upload") suspend fun upload(@Part file: MultipartBody.Part): Document
    @PATCH("documents/{id}") suspend fun rename(@Path("id") id: String, @Body name: Rename): Document
    @DELETE("documents/{id}") suspend fun delete(@Path("id") id: String): retrofit2.Response<Unit>
    @POST("chat") suspend fun chat(@Body input: Question): Answer
    @POST("summarize") suspend fun summarize(@Body input: Selection): Answer
    @POST("notes") suspend fun notes(@Body input: Selection): Answer
    @POST("quiz") suspend fun quiz(@Body input: Selection): Answer
    @POST("search") suspend fun search(@Body input: Question): List<Source>
}
