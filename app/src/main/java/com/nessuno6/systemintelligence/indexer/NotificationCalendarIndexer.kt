package com.nessuno6.systemintelligence.indexer

import android.Manifest
import android.app.Notification
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexPreferences
import com.nessuno6.systemintelligence.data.IndexedItem
import com.nessuno6.systemintelligence.data.IndexedType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CalendarIndexer(
    private val context: Context,
    private val db: IndexDatabase,
) {
    fun indexAll(shouldContinue: () -> Boolean): Int {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return 0
        }
        val existingMod = db.getModifiedMap(IndexedType.CALENDAR)
        val seenIds = HashSet<String>()
        val now = System.currentTimeMillis()
        val windowStart = now - 180L * 24L * 3600L * 1000L
        val windowEnd = now + 365L * 24L * 3600L * 1000L
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.EVENT_LOCATION,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.CALENDAR_DISPLAY_NAME,
        )

        var scanned = 0
        runCatching {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                projection,
                "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?",
                arrayOf(windowStart.toString(), windowEnd.toString()),
                "${CalendarContract.Events.DTSTART} DESC",
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(CalendarContract.Events._ID)
                val titleCol = c.getColumnIndexOrThrow(CalendarContract.Events.TITLE)
                val descCol = c.getColumnIndexOrThrow(CalendarContract.Events.DESCRIPTION)
                val locCol = c.getColumnIndexOrThrow(CalendarContract.Events.EVENT_LOCATION)
                val startCol = c.getColumnIndexOrThrow(CalendarContract.Events.DTSTART)
                val calCol = c.getColumnIndexOrThrow(CalendarContract.Events.CALENDAR_DISPLAY_NAME)

                while (c.moveToNext() && shouldContinue()) {
                    val eventId = c.getLong(idCol)
                    val itemId = "cal:$eventId"
                    seenIds += itemId
                    val startMs = c.getLong(startCol)
                    if (existingMod[itemId] == startMs) continue

                    val title = c.getString(titleCol).orEmpty().trim()
                    if (title.isEmpty()) continue
                    val desc = c.getString(descCol).orEmpty().trim().take(2000)
                    val loc = c.getString(locCol).orEmpty().trim()
                    val calName = c.getString(calCol).orEmpty().trim()
                    val whenStr = dateFmt.format(Date(startMs))
                    val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)

                    val subtitle = listOfNotNull(
                        whenStr,
                        loc.takeIf { it.isNotBlank() },
                        calName.takeIf { it.isNotBlank() },
                    ).joinToString(" • ")

                    db.upsertItem(
                        IndexedItem(
                            id = itemId,
                            type = IndexedType.CALENDAR,
                            title = title,
                            subtitle = subtitle,
                            bodyText = desc,
                            tags = "calendar event $calName $loc $whenStr".trim(),
                            uri = uri.toString(),
                            mimeType = "vnd.android.cursor.item/event",
                            timestampMs = startMs,
                            modifiedMs = startMs,
                        ),
                    )
                    scanned++
                }
            }
        }

        if (shouldContinue()) {
            db.pruneMissingIds(IndexedType.CALENDAR, seenIds)
        }
        return scanned
    }
}

/**
 * Passively records incoming notifications into the local index so the nighttime
 * charging NPU worker can generate semantic embeddings for them.
 */
class IntelligenceNotificationListenerService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (sbn.isOngoing) return

        val prefs = IndexPreferences(applicationContext)
        if (!prefs.indexNotifications24h) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val appLabel = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg)

        val itemId = "notif:${pkg}:${sbn.postTime}"
        val db = IndexDatabase.getInstance(applicationContext)
        db.upsertItem(
            IndexedItem(
                id = itemId,
                type = IndexedType.NOTIFICATION,
                title = title.ifBlank { appLabel },
                subtitle = appLabel,
                bodyText = text.take(2000),
                tags = "notification $appLabel $pkg",
                uri = "package:$pkg",
                mimeType = "text/plain",
                path = pkg,
                timestampMs = sbn.postTime,
                modifiedMs = sbn.postTime,
            ),
        )
        db.pruneNotificationsOlderThan24Hours()
    }
}
