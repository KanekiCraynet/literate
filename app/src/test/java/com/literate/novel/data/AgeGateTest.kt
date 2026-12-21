package com.literate.novel.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
class AgeGateTest {
    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("literate_age_gate", Context.MODE_PRIVATE)
            .edit().clear().commit()
        AgeGate.init(ctx)
    }

    private fun millisYearsAgo(years: Int): Long {
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        c.add(Calendar.YEAR, -years)
        return c.timeInMillis
    }

    @Test
    fun `no birth date means not adult`() {
        assertFalse(AgeGate.isAdult())
    }

    @Test
    fun `adult birth date unlocks`() {
        assertTrue(AgeGate.setBirthDate(millisYearsAgo(25)))
        assertTrue(AgeGate.isAdult())
    }

    @Test
    fun `minor stays locked`() {
        assertTrue(AgeGate.setBirthDate(millisYearsAgo(15)))
        assertFalse(AgeGate.isAdult())
    }

    @Test
    fun `birth date locks after first set`() {
        assertTrue(AgeGate.setBirthDate(millisYearsAgo(30)))
        assertFalse(AgeGate.setBirthDate(millisYearsAgo(10)))
        assertTrue(AgeGate.isAdult())
    }

    @Test
    fun `logout clears unlock`() {
        assertTrue(AgeGate.setBirthDate(millisYearsAgo(25)))
        assertTrue(AgeGate.isAdult())
        AgeGate.clearOnLogout()
        assertFalse(AgeGate.isAdult())
        assertTrue(AgeGate.birthDate() == null)
    }

    @Test
    fun `server birth date binds to its account only`() {
        assertTrue(AgeGate.applyServerBirthDate("2000-01-01", "user-a"))
        // No session in test: owner mismatch means invisible, locked.
        assertFalse(AgeGate.isAdult())
        assertFalse(AgeGate.applyServerBirthDate("bukan-tanggal", "user-a"))
        assertFalse(AgeGate.applyServerBirthDate("2000-01-01", ""))
    }

    @Test
    fun `gate changes bump version for library reload`() {
        val start = AgeGate.gateVersion
        assertTrue(AgeGate.setBirthDate(millisYearsAgo(25)))
        assertTrue(AgeGate.gateVersion > start)
        val afterSet = AgeGate.gateVersion
        AgeGate.clearOnLogout()
        assertTrue(AgeGate.gateVersion > afterSet)
    }

    @Test
    fun `adult item prefixes recognized`() {
        assertTrue(AgeGate.isAdultItem("nh_123"))
        assertTrue(AgeGate.isAdultItem("ms_slug"))
        assertFalse(AgeGate.isAdultItem("ki_slug"))
    }

    @Test
    fun `future date rejected`() {
        val future = System.currentTimeMillis() + 86_400_000L * 365
        assertFalse(AgeGate.setBirthDate(future))
        assertFalse(AgeGate.isAdult())
    }
}
