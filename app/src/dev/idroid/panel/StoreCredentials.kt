// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/**
 * What the port's App Store and iCloud Drive chain (guest/store, tools/sapd) needs of the
 * user's own Apple ID: the APNs identity (.p12) that signs as this device, and a FairPlay
 * credential for each pair of user and key, by which redwood_anisetted and redwood_fpdec
 * unlock and re-sign what the App Store downloads. Each comes from a file the user picks
 * (AppsPage), and lies under the guest's root, where iOS reads it.
 */
internal object StoreCredentials {
    private const val PICK_APNS_P12 = 0x4150
    private const val PICK_FP_CRED = 0x4650
    private const val APNS_P12_MIN_BYTES = 128
    private const val APNS_P12_MAX_BYTES = 65536
    private const val FP_CRED_BYTES = 16
    private const val MODE_OWNER_ONLY = 384   // 0600
    private const val MODE_OWNER_DIR = 448   // 0700
    private const val MODE_READABLE = 420    // 0644
    private val FP_SELECTOR = Regex("^[0-9a-fA-F]{8}:[0-9a-fA-F]{8}$")
    private const val ARMED = "private/var/containers/Bundle/Application/.rw_fpdec_armed"
    private val APNS_FILES = listOf("private/var/idroid/sapd/apns_identity.p12",
                                   "private/var/mobile/Library/ApplePushService/apns_identity.p12")

    /** A picked file past what is read of it. */
    private class TooLarge : IOException()

    private fun guestRoot(c: Context) = File(Kernel.home(c), "root")
    private fun fairplayDir(c: Context) = File(guestRoot(c), "private/var/idroid/fairplay")

    /** Whether an APNs identity is in place, and how many FairPlay credentials are. */
    fun hasApnsIdentity(c: Context): Boolean = APNS_FILES.any { File(guestRoot(c), it).isFile }

    fun countCredentials(c: Context): Int = fairplayDir(c).listFiles()?.count {
        it.isFile && !it.name.startsWith(".") && !it.name.endsWith(".tmp") &&
            it.name.lowercase(Locale.ROOT).endsWith(".cred")
    } ?: 0

    /** Asks Android for the APNs identity (.p12). */
    fun pickApns(a: SettingsActivity) = pick(a, PICK_APNS_P12)

    /** Asks Android for a FairPlay credential (credential.bin). */
    fun pickCredential(a: SettingsActivity) = pick(a, PICK_FP_CRED)

    private fun pick(a: SettingsActivity, request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try {
            a.startActivityForResult(intent, request)
        } catch (_: ActivityNotFoundException) {
            a.say(R.string.ipa_no_picker)
        }
    }

    /** What came back from the picker, when it was one of ours. */
    fun picked(a: SettingsActivity, request: Int, result: Int, data: Intent?) {
        if (result != Activity.RESULT_OK || data?.data == null) return
        when (request) {
            PICK_APNS_P12 -> importApns(a, data.data!!)
            PICK_FP_CRED -> importCredential(a, data.data!!)
        }
    }

    /** Both places the SAP signer looks in get the same file, for the owner alone. */
    private fun importApns(a: SettingsActivity, uri: Uri) {
        val bytes = pickedBytes(a, uri, APNS_P12_MAX_BYTES) ?: return
        if (bytes.size < APNS_P12_MIN_BYTES) return a.say(R.string.store_apns_invalid)
        for (name in APNS_FILES) if (write(a, File(guestRoot(a), name), bytes, MODE_OWNER_ONLY) == null) return
        a.changed()
        a.say(R.string.store_apns_imported)
    }

    /** Asks for the `<8hex_user>:<8hex_key>` pair a credential is for, then stores it under that name. */
    private fun importCredential(a: SettingsActivity, uri: Uri) {
        val bytes = pickedBytes(a, uri, FP_CRED_BYTES) ?: return
        if (bytes.size != FP_CRED_BYTES) return a.say(R.string.store_cred_invalid)
        val input = Dialogs.field(a).apply {
            hint = a.getString(R.string.store_cred_selector_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(32))
        }
        val dialog = Dialogs.builder(a).setTitle(R.string.store_cred_selector_title)
            .setMessage(R.string.store_cred_selector_message).setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null).show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener { store(a, input, bytes, dialog) }
    }

    /** Stores [bytes] for the selector typed, and tells redwood_fpdec to go over what is installed. */
    private fun store(a: SettingsActivity, input: EditText, bytes: ByteArray, dialog: Dialogs.Modal) {
        val selector = input.text.toString().trim()
        if (!FP_SELECTOR.matches(selector)) {
            input.error = a.getString(R.string.store_cred_selector_invalid)
            return
        }
        val name = selector.lowercase(Locale.ROOT).replace(':', '_') + ".cred"
        val dir = fairplayDir(a)
        if (!dir.isDirectory && !dir.mkdirs()) return failed(a, IOException("cannot create $dir"))
        try {
            Os.chmod(dir.path, MODE_OWNER_DIR)
        } catch (_: ErrnoException) {
            // The directory is the app's own already, made as its user.
        }
        if (write(a, File(dir, name), bytes, MODE_OWNER_ONLY) == null) return
        write(a, File(guestRoot(a), ARMED), "1\n".toByteArray(Charsets.UTF_8), MODE_READABLE)
        dialog.dismiss()
        a.changed()
        a.say(a.getString(R.string.store_cred_imported, name))
    }

    /** The picked file's bytes, at most [max] of them, or null once the user was told what was wrong. */
    private fun pickedBytes(a: SettingsActivity, uri: Uri, max: Int): ByteArray? = try {
        val stream = a.contentResolver.openInputStream(uri) ?: throw IOException("cannot open selection")
        stream.use { read(it, max) }
    } catch (_: TooLarge) {
        null  // the caller names the size it wanted
    } catch (e: IOException) {
        failed(a, e)
        null
    } catch (e: SecurityException) {
        failed(a, IOException(e.message, e))
        null
    }

    private fun read(stream: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > max) throw TooLarge()
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun failed(a: SettingsActivity, e: IOException) = a.say(a.getString(R.string.store_import_failed, e.message))

    /** Writes [data] to [target] as [mode], whole once it is there: null when that failed ([a] told). */
    private fun write(a: SettingsActivity, target: File, data: ByteArray, mode: Int): File? = try {
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) throw IOException("cannot create $parent")
        val tmp = File(parent, "." + target.name + ".tmp")
        try {
            FileOutputStream(tmp).use { it.write(data); it.fd.sync() }
            try {
                Os.chmod(tmp.path, mode)
            } catch (e: ErrnoException) {
                throw IOException("chmod failed for ${target.name}", e)
            }
            if (!tmp.renameTo(target)) throw IOException("cannot put $target in place")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        target
    } catch (e: IOException) {
        failed(a, e)
        null
    }
}
