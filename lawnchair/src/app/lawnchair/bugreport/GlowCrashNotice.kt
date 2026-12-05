/*
 * Copyright 2026 Glow Launcher contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.bugreport

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import java.io.File

/**
 * After a crash the launcher restarts and tells the user once, with the error text ready
 * to copy or share. The stock crash notification needs notification permission, which the
 * launcher usually doesn't have, so crashes on a phone otherwise leave no trace to send.
 */
object GlowCrashNotice {

    private const val FILE = "glow_last_crash.txt"

    /** Called from the uncaught-exception handler: must be quick and must not throw. */
    @JvmStatic
    fun save(context: Context, report: String) {
        File(context.filesDir, FILE).writeText(report)
    }

    /** Shows the last crash, if there is one, and forgets it. */
    @JvmStatic
    fun maybeShow(activity: Activity) {
        val file = File(activity.filesDir, FILE)
        if (!file.exists()) return
        val report = runCatching { file.readText() }.getOrNull()
        file.delete()
        if (report.isNullOrBlank()) return
        val ru = activity.resources.configuration.locales[0].language == "ru"
        val title = if (ru) "Glow перезапустился после ошибки" else "Glow restarted after an error"
        val message = if (ru) {
            "Скопируй текст ошибки и отправь его, чтобы её исправить."
        } else {
            "Copy the error text and send it so it can be fixed."
        }
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message + "\n\n" + report.lines().filter { it.isNotBlank() }.take(14).joinToString("\n"))
            .setPositiveButton(if (ru) "Копировать" else "Copy") { _, _ ->
                activity.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Glow crash", report))
                Toast.makeText(activity, if (ru) "Скопировано" else "Copied", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton(if (ru) "Поделиться" else "Share") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                activity.startActivity(Intent.createChooser(send, null))
            }
            .setNegativeButton(if (ru) "Закрыть" else "Close", null)
            .show()
    }
}
