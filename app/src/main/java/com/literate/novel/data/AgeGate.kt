package com.literate.novel.data

import android.content.Context
import java.util.Calendar
import java.util.TimeZone

/**
 * 18+ gate for adult sources (nhentai, MangaSusuku). Default hidden:
 * no birth date on file means not an adult. The date is stored locally
 * for guests and mirrored to the profile row when signed in; the
 * server locks it after first set.
 *
 * Plain Calendar math instead of java.time: minSdk 24 predates it and
 * core library desugaring is not enabled.
 */
object AgeGate {
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun prefs() = appContext?.getSharedPreferences("literate_age_gate", Context.MODE_PRIVATE)

    /** ISO date string (yyyy-MM-dd), or null when unset. */
    fun birthDate(): String? = prefs()?.getString("birth_date", null)

    fun isAdult(): Boolean {
        val raw = birthDate() ?: return false
        val parts = raw.split("-").mapNotNull { it.toIntOrNull() }
        if (parts.size != 3) return false
        val (year, month, day) = parts
        val now = Calendar.getInstance()
        var age = now.get(Calendar.YEAR) - year
        val monthNow = now.get(Calendar.MONTH) + 1
        if (monthNow < month || (monthNow == month && now.get(Calendar.DAY_OF_MONTH) < day)) age--
        return age >= 18
    }

    /** Returns false when a date is already locked in or implausible. */
    fun setBirthDate(epochMillisUtc: Long): Boolean {
        if (birthDate() != null) return false
        val picked = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = epochMillisUtc
        }
        val now = Calendar.getInstance()
        val year = picked.get(Calendar.YEAR)
        if (year < now.get(Calendar.YEAR) - 130) return false
        val pickedLocal = Calendar.getInstance().apply {
            set(year, picked.get(Calendar.MONTH), picked.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
        }
        if (pickedLocal.after(now)) return false
        val iso = "%04d-%02d-%02d".format(
            year, picked.get(Calendar.MONTH) + 1, picked.get(Calendar.DAY_OF_MONTH)
        )
        prefs()?.edit()?.putString("birth_date", iso)?.apply()
        return true
    }
}
