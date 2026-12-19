package me.proctor.shieldplayer.preview

import android.app.Application
import android.content.Context
import android.content.ContextParams
import android.content.SharedPreferences
import android.content.res.Configuration
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.view.Display
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * 1.37: decides, before anything else in the process runs, whether this process is a preview ([Preview.onProcessStart]).
 * In a preview process the application's files, cache, no-backup files and settings go to the preview folders through
 * a [PreviewContext], so every `applicationContext` in the app reads and writes preview folders only. Any other start
 * wipes what an earlier preview left.
 *
 * The base context itself stays the system's own (review M1): the framework casts an Application's base context to
 * ContextImpl when it delivers a manifest receiver (ActivityThread.handleReceiver), so a [PreviewContext] as the base
 * made a reminder alarm that fired during a preview crash the process before onReceive. The redirect is done here,
 * method by method, instead.
 */
class CatsEyeApp : Application() {
    /** The preview folders' context, in a preview process only. */
    @Volatile private var preview: PreviewContext? = null

    override fun attachBaseContext(base: Context) {
        val ctx = Preview.onProcessStart(base)
        super.attachBaseContext(base) // always the real ContextImpl (see above)
        // AndroidX (ProcessLifecycleOwner, startup) casts applicationContext to Application: the wrapper answers with
        // this app, whose own files and settings go to the preview folders through the overrides below.
        preview = (ctx as? PreviewContext)?.also { it.app = this }
    }

    override fun getFilesDir(): File = preview?.filesDir ?: super.getFilesDir()
    override fun getCacheDir(): File = preview?.cacheDir ?: super.getCacheDir()
    override fun getNoBackupFilesDir(): File = preview?.noBackupFilesDir ?: super.getNoBackupFilesDir()
    override fun getCodeCacheDir(): File = preview?.codeCacheDir ?: super.getCodeCacheDir()
    override fun getDataDir(): File = preview?.dataDir ?: super.getDataDir()
    override fun getExternalCacheDir(): File? = preview?.externalCacheDir ?: super.getExternalCacheDir()
    override fun getExternalCacheDirs(): Array<File> = preview?.externalCacheDirs ?: super.getExternalCacheDirs()
    override fun getExternalFilesDir(type: String?): File? = preview?.getExternalFilesDir(type) ?: super.getExternalFilesDir(type)
    override fun getExternalFilesDirs(type: String?): Array<File> = preview?.getExternalFilesDirs(type) ?: super.getExternalFilesDirs(type)
    override fun getDir(name: String, mode: Int): File = preview?.getDir(name, mode) ?: super.getDir(name, mode)
    override fun getDatabasePath(name: String): File = preview?.getDatabasePath(name) ?: super.getDatabasePath(name)
    override fun getFileStreamPath(name: String): File = preview?.getFileStreamPath(name) ?: super.getFileStreamPath(name)
    override fun openFileInput(name: String): FileInputStream = preview?.openFileInput(name) ?: super.openFileInput(name)
    override fun openFileOutput(name: String, mode: Int): FileOutputStream = preview?.openFileOutput(name, mode) ?: super.openFileOutput(name, mode)
    override fun deleteFile(name: String): Boolean = preview?.deleteFile(name) ?: super.deleteFile(name)
    override fun fileList(): Array<String> = preview?.fileList() ?: super.fileList()
    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
        preview?.getSharedPreferences(name, mode) ?: super.getSharedPreferences(name, mode)
    override fun deleteSharedPreferences(name: String?): Boolean = preview?.deleteSharedPreferences(name) ?: super.deleteSharedPreferences(name)
    override fun moveSharedPreferencesFrom(sourceContext: Context?, name: String?): Boolean =
        if (preview != null) false else super.moveSharedPreferencesFrom(sourceContext, name)
    override fun moveDatabaseFrom(sourceContext: Context?, name: String?): Boolean =
        if (preview != null) false else super.moveDatabaseFrom(sourceContext, name)

    // Re-check R4: databases, OBB and media folders, and every derived context stay in preview too.
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
        preview?.openOrCreateDatabase(name, mode, factory) ?: super.openOrCreateDatabase(name, mode, factory)
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
        preview?.openOrCreateDatabase(name, mode, factory, errorHandler) ?: super.openOrCreateDatabase(name, mode, factory, errorHandler)
    override fun deleteDatabase(name: String): Boolean = preview?.deleteDatabase(name) ?: super.deleteDatabase(name)
    override fun databaseList(): Array<String> = preview?.databaseList() ?: super.databaseList()
    override fun getObbDir(): File = preview?.obbDir ?: super.getObbDir()
    override fun getObbDirs(): Array<File> = preview?.obbDirs ?: super.getObbDirs()
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun getExternalMediaDirs(): Array<File> = preview?.externalMediaDirs ?: super.getExternalMediaDirs()

    /** A context made from the app is a preview context as well, while previewing. */
    private fun wrap(c: Context): Context = if (preview != null) PreviewContext(c, this) else c
    override fun createPackageContext(packageName: String, flags: Int): Context = wrap(super.createPackageContext(packageName, flags))
    override fun createContextForSplit(splitName: String): Context = wrap(super.createContextForSplit(splitName))
    override fun createConfigurationContext(overrideConfiguration: Configuration): Context = wrap(super.createConfigurationContext(overrideConfiguration))
    override fun createDisplayContext(display: Display): Context = wrap(super.createDisplayContext(display))
    @androidx.annotation.RequiresApi(34)
    override fun createDeviceContext(deviceId: Int): Context = wrap(super.createDeviceContext(deviceId))
    @androidx.annotation.RequiresApi(30)
    override fun createWindowContext(type: Int, options: Bundle?): Context = wrap(super.createWindowContext(type, options))
    @androidx.annotation.RequiresApi(31)
    override fun createWindowContext(display: Display, type: Int, options: Bundle?): Context = wrap(super.createWindowContext(display, type, options))
    @androidx.annotation.RequiresApi(31)
    override fun createContext(contextParams: ContextParams): Context = wrap(super.createContext(contextParams))
    @androidx.annotation.RequiresApi(30)
    override fun createAttributionContext(attributionTag: String?): Context = wrap(super.createAttributionContext(attributionTag))
    // Device-protected storage is somewhere Preview.wipe doesn't look: in preview it's the same preview store.
    override fun createDeviceProtectedStorageContext(): Context = if (preview != null) this else super.createDeviceProtectedStorageContext()

    /** Tests: whether this process redirects to preview folders. */
    internal val previewing get() = preview != null
}
