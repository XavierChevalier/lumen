package app.lumen.assistant.device

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import app.lumen.core.tools.device.Contact
import app.lumen.core.tools.device.ContactDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidContactDirectory(private val context: Context) : ContactDirectory {
    override suspend fun search(name: String): List<Contact> = withContext(Dispatchers.IO) {
        check(context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            "Permission Contacts non accordée — ouvre Lumen pour l'activer."
        }
        // Full name first, then first word ("Marie" from "Marie la voisine") if nothing matched.
        query(name).ifEmpty { name.trim().substringBefore(' ').takeIf { it != name.trim() }?.let(::query).orEmpty() }
    }

    private fun query(filter: String): List<Contact> {
        val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(filter))
        val byName = linkedMapOf<String, MutableList<String>>()
        context.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use { c ->
            val nameIdx = c.getColumnIndexOrThrow(Phone.DISPLAY_NAME)
            val numberIdx = c.getColumnIndexOrThrow(Phone.NUMBER)
            while (c.moveToNext()) {
                val display = c.getString(nameIdx) ?: continue
                val number = c.getString(numberIdx) ?: continue
                byName.getOrPut(display) { mutableListOf() } += number
            }
        }
        return byName.map { (n, phones) -> Contact(n, phones.distinct()) }
    }
}
