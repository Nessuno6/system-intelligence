package com.nessuno6.systemintelligence.indexer

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType

class AppContactIndexer(
    private val context: Context,
    private val db: IndexDatabase,
) {
    fun indexAll(
        includeApps: Boolean = true,
        includeContacts: Boolean = true,
        shouldContinue: () -> Boolean,
        onProgress: (String) -> Unit,
    ): Int {
        var count = 0
        if (includeApps) {
            count += indexApps(shouldContinue)
        }
        if (includeContacts && shouldContinue()) {
            count += indexContacts(shouldContinue)
        }
        onProgress("Indexed $count apps & contacts")
        return count
    }

    private fun indexApps(shouldContinue: () -> Boolean): Int {
        val pm = context.packageManager
        val existingMod = db.getModifiedMap(IndexedType.APP)
        val seenIds = HashSet<String>()
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = pm.queryIntentActivities(launcherIntent, 0)
        var scanned = 0

        for (ri in resolveInfos) {
            if (!shouldContinue()) break
            val pkg = ri.activityInfo?.packageName ?: continue
            val itemId = "app:$pkg"
            if (!seenIds.add(itemId)) continue

            val pkgInfo = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
            val lastUpdate = pkgInfo?.lastUpdateTime ?: 0L
            if (existingMod[itemId] == lastUpdate) continue

            val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
            db.upsertItem(
                IndexedItem(
                    id = itemId,
                    type = IndexedType.APP,
                    title = label,
                    subtitle = pkg,
                    tags = "app application $pkg",
                    uri = "package:$pkg",
                    mimeType = "application/vnd.android.package-archive",
                    path = pkg,
                    timestampMs = lastUpdate,
                    modifiedMs = lastUpdate,
                ),
            )
            scanned++
        }

        if (shouldContinue()) {
            db.pruneMissingIds(IndexedType.APP, seenIds)
        }
        return scanned
    }

    private fun indexContacts(shouldContinue: () -> Boolean): Int {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return 0
        }
        val existingMod = db.getModifiedMap(IndexedType.CONTACT)
        val seenIds = HashSet<String>()
        var scanned = 0

        val projection = arrayOf(
            ContactsContract.Contacts._ID,
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP,
        )

        runCatching {
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC",
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(ContactsContract.Contacts._ID)
                val nameCol = c.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                val updCol = c.getColumnIndexOrThrow(ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP)

                while (c.moveToNext() && shouldContinue()) {
                    val contactId = c.getLong(idCol)
                    val itemId = "contact:$contactId"
                    seenIds += itemId
                    val updated = c.getLong(updCol)
                    if (existingMod[itemId] == updated) continue

                    val name = c.getString(nameCol).orEmpty().trim()
                    if (name.isEmpty()) continue
                    val details = readContactPhonesAndEmails(contactId)
                    val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)

                    db.upsertItem(
                        IndexedItem(
                            id = itemId,
                            type = IndexedType.CONTACT,
                            title = name,
                            subtitle = details.firstOrNull().orEmpty(),
                            bodyText = details.joinToString(" • "),
                            tags = "contact person ${details.joinToString(" ")}",
                            uri = uri.toString(),
                            mimeType = ContactsContract.Contacts.CONTENT_ITEM_TYPE,
                            timestampMs = updated,
                            modifiedMs = updated,
                        ),
                    )
                    scanned++
                }
            }
        }

        if (shouldContinue()) {
            db.pruneMissingIds(IndexedType.CONTACT, seenIds)
        }
        return scanned
    }

    private fun readContactPhonesAndEmails(contactId: Long): List<String> {
        val values = LinkedHashSet<String>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                arrayOf(contactId.toString()),
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    c.getString(0)?.trim()?.takeIf { it.isNotBlank() }?.let(values::add)
                }
            }
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS),
                "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
                arrayOf(contactId.toString()),
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    c.getString(0)?.trim()?.takeIf { it.isNotBlank() }?.let(values::add)
                }
            }
        }
        return values.take(5)
    }
}
