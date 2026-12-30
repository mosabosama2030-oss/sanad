/*
 * A restore the user asks for now and the app performs at the next launch, before Room opens
 * either database file.
 *
 * Swapping the two files under live Room handles is a silent wrong state: the open handles keep
 * writing to the file they opened, so the restore looks done and the next message lands in the old
 * file. So the picker only stages the zip here; Application.onCreate applies it before Koin hands
 * out AppDB, and the outcome is written down so the memory screen can say what actually happened
 * instead of leaving him to guess.
 */
package io.shubham0204.smollmandroid.data

import android.content.Context
import java.io.File
import java.io.InputStream

object PendingRestore {

    private const val ZIP = "pending-restore.zip"
    private const val OUTCOME = "pending-restore.txt"

    fun zip(context: Context): File = File(context.filesDir, ZIP)

    fun isPending(context: Context): Boolean = zip(context).exists()

    /**
     * Copy the picked file in and check it, before it is accepted. Nothing is swapped here: the
     * databases are open, and the swap has to happen before they are. Returns null when it is
     * staged, or the sentence to show when it is not: a photo, a backup from a newer build, or a
     * file this build could never open is refused now, while he can still pick a different one.
     */
    fun stage(context: Context, input: InputStream): String? {
        val target = zip(context)
        val temp = File(context.filesDir, "$ZIP.tmp")
        return try {
            temp.outputStream().use { out -> input.copyTo(out) }
            if (temp.length() == 0L) {
                temp.delete()
                return "الملف فاضي. مغيرتش حاجة."
            }
            val manifest =
                BackupContainer.readManifest(temp) ?: run {
                    temp.delete()
                    return BackupContainer.NOT_A_BACKUP
                }
            BackupContainer.checkManifest(
                manifest = manifest,
                supported = BackupFiles.supported(),
                upgradable = setOf(BackupContainer.APP_DB),
            )?.let {
                temp.delete()
                return it.message
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            null
        } catch (e: Exception) {
            temp.delete()
            "مقدرتش أقرا الملف ده: ${e.message ?: "خطأ مش معروف"}. مغيرتش حاجة."
        }
    }

    /**
     * Called once from Application.onCreate, before Room is created. Returns the sentence the memory
     * screen should show, or null when there was nothing pending.
     */
    fun apply(context: Context): String? {
        val zip = zip(context)
        if (!zip.exists()) return null
        val outcome =
            try {
                // Nothing is open yet: this runs in Application.onCreate, before Koin builds AppDB.
                when (val result = BackupFiles.restore(context, zip, onClose = {})) {
                    is BackupContainer.Result.Ok -> "النسخة اترجعت: ${result.restored.size} قواعد بيانات."
                    is BackupContainer.Result.Refused -> result.message
                }
            } catch (e: Exception) {
                "النسخة ما اترجعتش: ${e.message ?: "خطأ مش معروف"}"
            }
        // Deleted after the attempt, either way: a refused backup is not worth retrying on every
        // launch, and he is told what happened instead.
        zip.delete()
        runCatching { File(context.filesDir, OUTCOME).writeText(outcome) }
        return outcome
    }

    /** Read once and clear, so the sentence is shown on the launch after the restore and not again. */
    fun takeOutcome(context: Context): String? {
        val file = File(context.filesDir, OUTCOME)
        if (!file.exists()) return null
        val text = runCatching { file.readText() }.getOrNull()
        file.delete()
        return text
    }
}
