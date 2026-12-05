package com.yingsheng.hayloufun.hr.dials

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.io.FileNotFoundException

/**
 * Dedicated read-only ContentProvider serving ONLY the validated staged Watch 4S watchface
 * at content://com.yingsheng.hayloufun.hr.dial/ls25plate.bin.
 *
 * Security & Safety:
 *   - Read-only (insert/update/delete all throw UnsupportedOperationException).
 *   - Strictly matches ONLY "/ls25plate.bin" — never exposes .fit files or any other app data.
 *   - Re-validates the staged .bin via WatchfaceValidator before returning a FileDescriptor,
 *     so a truncated or corrupt binary can NEVER be handed off to Haylou Fun.
 */
class DialBridgeProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("DialBridgeProvider is read-only")
        }
        if (uri.path != "/ls25plate.bin") {
            throw FileNotFoundException("Unknown dial path: ${uri.path}")
        }
        val ctx = context ?: throw FileNotFoundException("No context")
        val file = DialStager.getStagedBinFile(ctx)
        if (!file.isFile) {
            throw FileNotFoundException("No watchface staged")
        }
        val bytes = file.readBytes()
        val check = WatchfaceValidator.validate(bytes)
        if (!check.valid) {
            Log.e(TAG, "Refusing to serve invalid watchface: ${check.reason}")
            throw FileNotFoundException("Staged watchface failed validation: ${check.reason}")
        }
        Log.i(TAG, "Serving validated Watch 4S dial (${bytes.size} B, ${check.flashSectors} sectors)")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/octet-stream"
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = throw UnsupportedOperationException("Read-only")
    override fun delete(u: Uri, s: String?, a: Array<out String>?): Int = throw UnsupportedOperationException("Read-only")
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = throw UnsupportedOperationException("Read-only")

    companion object {
        private const val TAG = "DialBridgeProvider"
        const val AUTHORITY = "com.yingsheng.hayloufun.hr.dial"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY/ls25plate.bin")
    }
}

/**
 * Atomic, validator-gated staging store for Watch 4S .bin watchfaces.
 */
object DialStager {

    private const val PREFS = "velopulse_dials"
    private const val KEY_NAME = "staged_name"
    private const val KEY_SIZE = "staged_size"
    private const val KEY_SECTORS = "staged_sectors"
    private const val KEY_TS = "staged_ts"

    data class StagedInfo(
        val name: String,
        val sizeBytes: Int,
        val flashSectors: Int,
        val stagedAtMs: Long
    )

    fun getStagedDir(ctx: Context): File = File(ctx.filesDir, "staged_dial").apply { mkdirs() }

    fun getStagedBinFile(ctx: Context): File = File(getStagedDir(ctx), "ls25plate.bin")

    /**
     * Validate and atomically stage a Watch 4S .bin watchface.
     * Throws IllegalArgumentException if WatchfaceValidator rejects the binary.
     */
    fun stage(ctx: Context, displayName: String, bytes: ByteArray): WatchfaceValidator.ValidationResult {
        val result = WatchfaceValidator.validate(bytes)
        if (!result.valid) {
            throw IllegalArgumentException(result.reason)
        }
        val dir = getStagedDir(ctx)
        val tmp = File(dir, "ls25plate.bin.tmp")
        val target = File(dir, "ls25plate.bin")
        tmp.writeBytes(bytes)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_NAME, displayName)
            .putInt(KEY_SIZE, result.sizeBytes)
            .putInt(KEY_SECTORS, result.flashSectors)
            .putLong(KEY_TS, System.currentTimeMillis())
            .apply()
        return result
    }

    fun getStagedInfo(ctx: Context): StagedInfo? {
        if (!getStagedBinFile(ctx).isFile) return null
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val name = sp.getString(KEY_NAME, null) ?: return null
        return StagedInfo(
            name = name,
            sizeBytes = sp.getInt(KEY_SIZE, 0),
            flashSectors = sp.getInt(KEY_SECTORS, 0),
            stagedAtMs = sp.getLong(KEY_TS, 0L)
        )
    }

    fun clearStaged(ctx: Context) {
        getStagedBinFile(ctx).delete()
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
