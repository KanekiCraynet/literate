package com.literate.novel.data

import android.content.Context
import java.time.LocalDate
import java.time.Period

/**
 * 18+ gate for adult sources (nhentai, MangaSusuku). Default hidden:
 * no birth date on file means not an adult. The date is stored locally
 * for guests and mirrored to the profile row when signed in; the
 * server locks it after first set.
 */
object AgeGate {
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun prefs() = appContext?.getSharedPreferences("literate_age_gate", Context.MODE_PRIVATE)

    fun birthDate(): LocalDate? {
        val raw = prefs()?.getString("birth_date", null) ?: return null
        return runCatching { LocalDate.parse(raw) }.getOrNull()
    }

    fun isAdult(): Boolean {
        val birth = birthDate() ?: return false
        return Period.between(birth, LocalDate.now()).years >= 18
    }

    /** Returns false when a date is already locked in. */
    fun setBirthDate(date: LocalDate): Boolean {
        if (birthDate() != null) return false
        if (date.isAfter(LocalDate.now()) || date.isBefore(LocalDate.now().minusYears(130))) return false
        prefs()?.edit()?.putString("birth_date", date.toString())?.apply()
        return true
    }
}
