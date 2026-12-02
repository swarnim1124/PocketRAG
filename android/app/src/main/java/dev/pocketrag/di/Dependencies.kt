package dev.pocketrag.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.pocketrag.data.History
import dev.pocketrag.data.PocketDatabase
import dev.pocketrag.data.PocketData
import dev.pocketrag.data.Repository
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object Dependencies {
    @Provides fun data(repository: Repository): PocketData = repository

    @Provides @Singleton fun history(@ApplicationContext context: Context): History =
        Room.databaseBuilder(context, PocketDatabase::class.java, "pocketrag.db").build().history()
}
