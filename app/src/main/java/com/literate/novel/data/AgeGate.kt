package com.literate.novel.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Calendar
import java.util.TimeZone

/**
 * 18+ gate for adult sources (nhentai, MangaSusuku,
 * LightNovelsAI, per-title adult novel signals). Default hidden:
 * no birth date on file means not an adult. The date is stored locally
 * for guests and mirrored to the profile row when signed in; the
 * server locks it after first set.
 *
 * Plain Calendar math instead of java.time: minSdk 24 predates it and
 * core library desugaring is not enabled.
 */
object AgeGate {
    private var appContext: Context? = null

    /**
     * Bumped on every gate change (set, bind, server apply,
     * logout clear) so snapshotFlow observers reload: prefs are
     * not snapshot state, and a logout that changes no collection
     * would otherwise leave adult covers on an open library.
     */
    var gateVersion by mutableStateOf(0)
        private set

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun prefs() = appContext?.getSharedPreferences("literate_age_gate", Context.MODE_PRIVATE)

    private fun currentOwnerId(): String = GuestStorage.loadSupabaseUserId().trim()

    /**
     * ISO date string (yyyy-MM-dd) for the current identity only.
     * A date set by another account (or as guest while signed in) is
     * invisible: unlock never carries across accounts.
     */
    fun birthDate(): String? {
        val p = prefs() ?: return null
        val date = p.getString("birth_date", null) ?: return null
        val owner = p.getString("birth_date_owner", "") ?: ""
        return if (owner == currentOwnerId()) date else null
    }

    fun isAdultItem(itemId: String): Boolean =
        itemId.startsWith("nh_") || itemId.startsWith("ms_") ||
            // LightNovelsAI gated whole (owner decision 23 Dec
            // 2026): mature-heavy catalog, no per-title signal.
            itemId.startsWith("lnai_") ||
            itemId in adultItemIds()

    /** Per-title adult ids persist so offline/unknown entries
     * stay gated after the catalog row leaves memory. */
    fun rememberAdultItems(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val p = prefs() ?: return
        val merged = adultItemIds() + ids
        p.edit().putStringSet("adult_item_ids", merged).apply()
    }

    private fun adultItemIds(): Set<String> =
        prefs()?.getStringSet("adult_item_ids", emptySet())
            ?: emptySet()

    /**
     * Delete adult caches (catalog rows + image/API cache) so a
     * locked gate never inherits the previous adult session's
     * covers or responses. Adult downloads stay on disk but are
     * access-locked while locked (DownloadManager).
     */
    fun purgeAdultCaches() {
        CatalogCache.purgeAdultAsync()
        LiterateCache.purgeForGateLock()
    }

    /** Logout removes the unlock entirely; next login re-reads server. */
    fun clearOnLogout() {
        prefs()?.edit()?.remove("birth_date")?.remove("birth_date_owner")?.apply()
        gateVersion++
        purgeAdultCaches()
    }

    /**
     * Server read-back on login: the profile row is authoritative and
     * locked server-side, so it replaces any local value for this uid.
     */
    fun applyServerBirthDate(isoDate: String, userId: String): Boolean {
        val clean = isoDate.trim()
        if (userId.isBlank()) return false
        if (!isPlausibleIsoDate(clean)) return false
        val p = prefs() ?: return false
        p.edit().putString("birth_date", clean)
            .putString("birth_date_owner", userId).apply()
        gateVersion++
        // A server date that locks the gate (underage account)
        // must not keep the previous session's adult caches.
        if (isAdult()) LiterateCache.onGateUnlocked()
        else purgeAdultCaches()
        return true
    }

    /** Guest-set date binds to the account on first login; returns it. */
    fun bindGuestToAccount(userId: String): String? {
        val p = prefs() ?: return null
        if (userId.isBlank()) return null
        val owner = p.getString("birth_date_owner", "") ?: ""
        val date = p.getString("birth_date", null) ?: return null
        if (owner.isNotBlank()) return null
        p.edit().putString("birth_date_owner", userId).apply()
        gateVersion++
        if (isAdult()) LiterateCache.onGateUnlocked()
        return date
    }

    /** Real calendar date, not future, within a human lifespan.
     * A regex-shaped impossibility (2000-02-31, 2999-01-01)
     * must never become the locked date. */
    internal fun isPlausibleIsoDate(iso: String): Boolean {
        val parts = iso.split("-").mapNotNull { it.toIntOrNull() }
        if (parts.size != 3 || iso.length != 10) return false
        val (year, month, day) = parts
        if (month !in 1..12 || day !in 1..31) return false
        val cal = Calendar.getInstance().apply {
            isLenient = false
            clear()
            set(year, month - 1, day)
        }
        val valid = runCatching { cal.timeInMillis }.isSuccess &&
            cal.get(Calendar.YEAR) == year &&
            cal.get(Calendar.MONTH) == month - 1 &&
            cal.get(Calendar.DAY_OF_MONTH) == day
        if (!valid) return false
        val now = Calendar.getInstance()
        if (year < now.get(Calendar.YEAR) - 130) return false
        return !cal.after(now)
    }

    fun isAdult(): Boolean {
        val raw = birthDate() ?: return false
        if (!isPlausibleIsoDate(raw)) return false
        val parts = raw.split("-").mapNotNull { it.toIntOrNull() }
        val (year, month, day) = parts
        val now = Calendar.getInstance()
        var age = now.get(Calendar.YEAR) - year
        val monthNow = now.get(Calendar.MONTH) + 1
        if (monthNow < month || (monthNow == month && now.get(Calendar.DAY_OF_MONTH) < day)) age--
        return age >= 18
    }

    /** Returns false when a date is already locked in or implausible.
     * The lock is on ANY stored date, not only one visible to the
     * current identity: birthDate() hides another owner's date, so
     * checking it let a signed-in account overwrite (and unlock
     * past) a guest/underage date locked on this device. */
    fun setBirthDate(epochMillisUtc: Long): Boolean {
        val p = prefs() ?: return false
        if (p.getString("birth_date", null) != null) return false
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
        p.edit().putString("birth_date", iso)
            .putString("birth_date_owner", currentOwnerId()).apply()
        gateVersion++
        if (isAdult()) LiterateCache.onGateUnlocked()
        else purgeAdultCaches()
        return true
    }
}
