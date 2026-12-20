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
    fun `future date rejected`() {
        val future = System.currentTimeMillis() + 86_400_000L * 365
        assertFalse(AgeGate.setBirthDate(future))
        assertFalse(AgeGate.isAdult())
    }
}
