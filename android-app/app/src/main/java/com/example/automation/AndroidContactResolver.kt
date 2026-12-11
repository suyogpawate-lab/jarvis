package com.example.automation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.core.content.ContextCompat

sealed interface ContactLookupResult {
    data class Found(val displayName: String, val number: String) : ContactLookupResult
    data class Ambiguous(val candidates: List<String>) : ContactLookupResult
    data object NotFound : ContactLookupResult
    data object PermissionRequired : ContactLookupResult
}

/**
 * Resolves a spoken/text contact name against the device address book.
 * The phone number is read from ContactsContract on demand and is never copied
 * into JARVIS preferences or chat memory.
 */
class AndroidContactResolver(private val context: Context) {
    fun resolve(recipient: String, rememberedContactFacts: List<String> = emptyList()): ContactLookupResult {
        val query = recipient.trim()
        if (query.isBlank()) return ContactLookupResult.NotFound

        val digits = query.filter(Char::isDigit)
        if (digits.length in 7..15 && query.all { it.isDigit() || it in "+ -()." }) {
            return ContactLookupResult.Found(query, query)
        }

        // A number explicitly saved by the owner through JARVIS's memory command
        // is a fallback when the person is not in Android Contacts.
        val rememberedPattern = Regex("""^(.+?)'s (?:WhatsApp/)?phone number is ([+\\d][\\d\\s\\-()]*)$""", RegexOption.IGNORE_CASE)
        val remembered = rememberedContactFacts.mapNotNull { fact ->
            val match = rememberedPattern.matchEntire(fact.trim()) ?: return@mapNotNull null
            val name = match.groupValues[1].trim()
            val number = match.groupValues[2].trim()
            if (name.equals(query, ignoreCase = true) &&
                number.filter(Char::isDigit).length in 7..15
            ) name to number else null
        }.distinctBy { it.second.filter(Char::isDigit) }
        if (remembered.size == 1) {
            return ContactLookupResult.Found(remembered[0].first, remembered[0].second)
        }
        if (remembered.size > 1) {
            return ContactLookupResult.Ambiguous(remembered.take(6).map { (name, number) -> "$name — $number" })
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) return ContactLookupResult.PermissionRequired

        val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(query))
        val projection = arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.CONTACT_ID)
        val rows = linkedMapOf<String, Pair<String, String>>()
        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${Phone.DISPLAY_NAME} COLLATE NOCASE ASC"
            )?.use { cursor ->
                val nameColumn = cursor.getColumnIndex(Phone.DISPLAY_NAME)
                val numberColumn = cursor.getColumnIndex(Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameColumn)?.trim().orEmpty()
                    val number = cursor.getString(numberColumn)?.trim().orEmpty()
                    val normalized = number.filter(Char::isDigit)
                    if (name.isNotBlank() && normalized.length in 7..15) {
                        rows.putIfAbsent(normalized, name to number)
                    }
                }
            }
        }.getOrElse { return ContactLookupResult.NotFound }

        if (rows.isEmpty()) return ContactLookupResult.NotFound

        val exact = rows.values.filter { it.first.equals(query, ignoreCase = true) }
        val selected = if (exact.isNotEmpty()) exact else rows.values.filter {
            it.first.contains(query, ignoreCase = true) ||
                query.contains(it.first, ignoreCase = true)
        }
        return when (selected.size) {
            0 -> ContactLookupResult.NotFound
            1 -> ContactLookupResult.Found(selected[0].first, selected[0].second)
            else -> ContactLookupResult.Ambiguous(
                selected.take(6).map { (name, number) -> "$name — $number" }
            )
        }
    }
}
