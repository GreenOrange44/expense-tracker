package dev.swayam.expensetracker.core

import java.security.SecureRandom
import java.util.UUID

/**
 * IDs are generated on the phone, not by the database (schema §2), so rows can be
 * created offline and later pushed to Supabase without clashing.
 */
object Ids {
    private val random = SecureRandom()

    /**
     * UUIDv7: the first 48 bits are the Unix time in milliseconds, the rest random.
     * New IDs therefore sort by creation time, which keeps database indexes efficient.
     */
    fun newId(nowMillis: Long = System.currentTimeMillis()): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        for (i in 0 until 6) {
            bytes[i] = (nowMillis ushr (40 - 8 * i)).toByte()
        }
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x70).toByte() // version = 7
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte() // RFC 4122 variant
        val hex = bytes.joinToString("") { "%02x".format(it) }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20)}"
    }

    /**
     * Same input → same ID, every time and on every device. Used for seed data
     * (default categories, the Cash account): if the app is reinstalled, the seeds
     * get the SAME ids as the copies already in Supabase, instead of duplicates.
     */
    fun deterministic(key: String): String = UUID.nameUUIDFromBytes(key.toByteArray()).toString()
}
