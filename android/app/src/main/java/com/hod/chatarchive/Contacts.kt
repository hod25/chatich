package com.hod.chatarchive

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import java.util.TreeMap

object Contacts {
    private const val WHATSAPP_PROFILE = "vnd.android.cursor.item/vnd.com.whatsapp.profile"

    class Entry(val name: String, val contactId: Long, val hasPhoto: Boolean)

    fun allowed(context: Context) =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** International number (digits only) -> contact. WhatsApp's own entries win: their number is exact. */
    fun read(context: Context): Map<String, Entry> {
        val phones = TreeMap<String, Entry>()
        val whatsapp = TreeMap<String, Entry>()
        context.contentResolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.MIMETYPE, Data.DATA1, Phone.NORMALIZED_NUMBER, Data.DISPLAY_NAME, Data.CONTACT_ID, Data.PHOTO_ID),
            "${Data.MIMETYPE} IN (?, ?)", arrayOf(Phone.CONTENT_ITEM_TYPE, WHATSAPP_PROFILE), null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(3)?.replace(Regex("[\\r\\n]+"), " ")?.trim().orEmpty()
                val fromWhatsapp = c.getString(0) == WHATSAPP_PROFILE
                val number = (if (fromWhatsapp) c.getString(1)?.substringBefore('@') else c.getString(2))
                    ?.filter { it in '0'..'9' }.orEmpty()
                if (name.isEmpty() || number.length !in 6..15) continue
                (if (fromWhatsapp) whatsapp else phones)[number] = Entry(name, c.getLong(4), !c.isNull(5))
            }
        }
        return phones + whatsapp
    }

    fun toCsv(contacts: Map<String, Entry>): ByteArray =
        contacts.entries.joinToString("") { "${it.key},${it.value.name}\n" }.toByteArray()

    fun photo(context: Context, entry: Entry): ByteArray? = runCatching {
        val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, entry.contactId)
        ContactsContract.Contacts.openContactPhotoInputStream(context.contentResolver, uri, true)?.use { it.readBytes() }
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}
