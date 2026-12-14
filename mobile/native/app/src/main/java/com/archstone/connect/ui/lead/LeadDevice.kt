package com.archstone.connect.ui.lead

import android.content.Context
import android.content.Intent
import android.provider.ContactsContract
import androidx.core.content.FileProvider
import java.io.File

/** The phone's own apps for the lead page: the contacts app (save contact) and a file viewer (KYC documents). */
object LeadDevice {
    /**
     * Web "Save contact" (downloadVcard): on a phone, the contacts app's own "new contact" screen with the name, number
     * and email filled in; if there is no contacts app, the same vCard the web downloads, opened from the private cache.
     */
    fun saveContact(context: Context, name: String, phone: String, email: String?, onError: (String) -> Unit) {
        if (phone.isBlank()) return onError("This lead has no number to save.")
        val insert = Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
            .putExtra(ContactsContract.Intents.Insert.NAME, name)
            .putExtra(ContactsContract.Intents.Insert.PHONE, phone)
            .putExtra(ContactsContract.Intents.Insert.PHONE_TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            .putExtra(ContactsContract.Intents.Insert.COMPANY, "Archstone lead")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!email.isNullOrBlank()) insert.putExtra(ContactsContract.Intents.Insert.EMAIL, email)
        if (runCatching { context.startActivity(insert) }.isSuccess) return
        runCatching {
            val dir = File(context.cacheDir, "attachments").apply { mkdirs() }
            val file = File(dir, LeadRules.vcardFileName(name))
            file.writeText(LeadRules.vcard(name, phone, email))
            view(context, file, "text/x-vcard", onError)
        }.onFailure { onError("No contacts app on this phone.") }
    }

    /** Opens a file from the private cache read-only in a viewer app, through the app's FileProvider. */
    fun view(context: Context, file: File, mime: String, onError: (String) -> Unit) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { onError("No app on this phone can open this file.") }
    }
}
