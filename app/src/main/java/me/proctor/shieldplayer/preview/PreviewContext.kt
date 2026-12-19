package me.proctor.shieldplayer.preview

import android.content.Context
import android.content.ContextWrapper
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
 * 1.37: the app's context while previewing. Files, cache, no-backup files and settings all live under preview folders
 * (`files/preview`, `cache/preview`, `no_backup/preview`, settings named `preview__*`), which [Preview.wipe] deletes.
 * [getApplicationContext] returns this wrapper, so code that keeps `ctx.applicationContext` stays inside preview too.
 */
class PreviewContext(base: Context, app: Context? = null) : ContextWrapper(base) {
    /** The Application this wraps for (set by CatsEyeApp), so `applicationContext` is still an Application (AndroidX casts it). */
    @Volatile var app: Context? = app
    private fun sub(dir: File): File = File(dir, Preview.DIR).apply { mkdirs() }

    /** The application (itself built on a PreviewContext) for an activity's wrapper; this wrapper for the application's. */
    override fun getApplicationContext(): Context = app ?: this
    override fun getFilesDir(): File = sub(baseContext.filesDir)
    override fun getCacheDir(): File = sub(baseContext.cacheDir)
    override fun getNoBackupFilesDir(): File = sub(baseContext.noBackupFilesDir)
    override fun getCodeCacheDir(): File = File(sub(baseContext.cacheDir), "code").apply { mkdirs() }
    override fun getDataDir(): File = sub(baseContext.filesDir)
    override fun getExternalCacheDir(): File = File(cacheDir, "external").apply { mkdirs() }
    override fun getExternalCacheDirs(): Array<File> = arrayOf(externalCacheDir)
    override fun getExternalFilesDir(type: String?): File = File(filesDir, "external/${type ?: ""}").apply { mkdirs() }
    override fun getExternalFilesDirs(type: String?): Array<File> = arrayOf(getExternalFilesDir(type))
    override fun getDir(name: String, mode: Int): File = File(filesDir, "app_$name").apply { mkdirs() }
    override fun getDatabasePath(name: String): File = File(filesDir, "databases/$name").also { it.parentFile?.mkdirs() }
    override fun getFileStreamPath(name: String): File = File(filesDir, name)
    override fun openFileInput(name: String): FileInputStream = FileInputStream(File(filesDir, name))
    override fun openFileOutput(name: String, mode: Int): FileOutputStream = FileOutputStream(File(filesDir, name), mode and Context.MODE_APPEND != 0)
    override fun deleteFile(name: String): Boolean = File(filesDir, name).delete()
    override fun fileList(): Array<String> = filesDir.list() ?: emptyArray()
    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
        baseContext.getSharedPreferences(Preview.PREFS_PREFIX + (name ?: "null"), mode)
    override fun deleteSharedPreferences(name: String?): Boolean = baseContext.deleteSharedPreferences(Preview.PREFS_PREFIX + (name ?: "null"))
    override fun moveSharedPreferencesFrom(sourceContext: Context?, name: String?): Boolean = false
    override fun moveDatabaseFrom(sourceContext: Context?, name: String?): Boolean = false

    // Re-check R4: databases, OBB and media folders, and every derived context stay in preview too.
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
    override fun deleteDatabase(name: String): Boolean = SQLiteDatabase.deleteDatabase(getDatabasePath(name))
    override fun databaseList(): Array<String> = File(filesDir, "databases").list() ?: emptyArray()
    override fun getObbDir(): File = File(filesDir, "obb").apply { mkdirs() }
    override fun getObbDirs(): Array<File> = arrayOf(obbDir)
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getExternalMediaDirs(): Array<File> = arrayOf(File(filesDir, "media").apply { mkdirs() })

    /** A context made from this one is a preview context as well. */
    private fun wrap(c: Context): Context = PreviewContext(c, app)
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
    override fun createDeviceProtectedStorageContext(): Context = this
}
