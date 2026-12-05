package com.moni.cloudmerge.di

import android.content.Context
import androidx.room.Room
import com.moni.cloudmerge.core.net.Throttle
import com.moni.cloudmerge.data.auth.GoogleAuthManager
import com.moni.cloudmerge.data.db.AppDatabase
import com.moni.cloudmerge.data.drive.DriveApi
import com.moni.cloudmerge.domain.allocation.AllocationEngine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.Cache
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.NAME).build()

    @Provides fun accountDao(db: AppDatabase) = db.accounts()
    @Provides fun fileDao(db: AppDatabase) = db.files()
    @Provides fun favoriteDao(db: AppDatabase) = db.favorites()
    @Provides fun recentDao(db: AppDatabase) = db.recents()
    @Provides fun transferDao(db: AppDatabase) = db.transfers()
    @Provides fun chunkDao(db: AppDatabase) = db.chunks()
    @Provides fun backupDao(db: AppDatabase) = db.backup()
    @Provides fun syncDao(db: AppDatabase) = db.sync()
    @Provides fun mediaBackupDao(db: AppDatabase) = db.media()

    /** HTTPS only (TLS 1.2+), no logging interceptor: request headers carry bearer tokens. */
    @Provides @Singleton
    fun okHttp(@ApplicationContext context: Context): OkHttpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.RESTRICTED_TLS, ConnectionSpec.MODERN_TLS))
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .cache(Cache(File(context.cacheDir, "http"), 50L * 1024 * 1024))
        .build()

    @Provides @Singleton
    fun driveApi(http: OkHttpClient, auth: GoogleAuthManager): DriveApi = DriveApi(http, auth)

    @Provides @Singleton
    fun throttle(): Throttle = Throttle()

    @Provides @Singleton
    fun allocationEngine(): AllocationEngine = AllocationEngine()
}
