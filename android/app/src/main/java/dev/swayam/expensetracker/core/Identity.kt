package dev.swayam.expensetracker.core

/** How "this is me" values are compared: shared by setup (no duplicates) and ingestion (matching). */
object Identity {
    /** "Swayam  Chaurasia" and "SWAYAM CHAURASIA" are the same name. */
    fun normalize(value: String): String = value.replace(Regex("\\s+"), " ").trim().uppercase()
}
