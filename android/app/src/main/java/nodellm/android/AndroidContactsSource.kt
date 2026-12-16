package nodellm.android

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import nodellm.gateway.BuiltinService
import nodellm.gateway.Contact
import nodellm.gateway.ContactsSource

/** Contacts matched by the provider's name filter, then their numbers and addresses. Reads only. */
internal class AndroidContactsSource(private val context: Context, private val permissions: AndroidServicePermissions) : ContactsSource {
    override fun search(query: String, maximum: Int): List<Contact> = permissions.guarded(BuiltinService.CONTACTS) {
        val matches = mutableListOf<Pair<String, String>>()
        val filter = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(query))
        context.contentResolver.query(filter, arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            null, null, null)?.use { cursor ->
            while (matches.size < maximum && cursor.moveToNext()) matches += cursor.getString(0) to cursor.getString(1).orEmpty()
        }
        matches.map { (id, name) -> Contact(name, values(id, Phone.CONTENT_URI, Phone.CONTACT_ID, Phone.NUMBER), values(id, Email.CONTENT_URI, Email.CONTACT_ID, Email.ADDRESS)) }
    }

    private fun values(contactId: String, table: Uri, idColumn: String, valueColumn: String): List<String> {
        val found = mutableListOf<String>()
        context.contentResolver.query(table, arrayOf(valueColumn), "$idColumn = ?", arrayOf(contactId), null)?.use { cursor ->
            while (found.size < MAX_VALUES && cursor.moveToNext()) cursor.getString(0)?.takeIf { it.isNotBlank() }?.let(found::add)
        }
        return found
    }

    private companion object { const val MAX_VALUES = 3 }
}
