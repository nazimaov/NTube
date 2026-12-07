package tv.lumen.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResumePolicyTest {
    @Test
    fun `продолжение только между 5 и 95 процентами`() {
        assertNull(ResumePolicy.resumePosition(40_000, 1_000_000))
        assertEquals(50_000L, ResumePolicy.resumePosition(50_000, 1_000_000))
        assertEquals(500_000L, ResumePolicy.resumePosition(500_000, 1_000_000))
        assertEquals(950_000L, ResumePolicy.resumePosition(950_000, 1_000_000))
        assertNull(ResumePolicy.resumePosition(960_000, 1_000_000))
        assertNull(ResumePolicy.resumePosition(10_000, 0))
        assertNull(ResumePolicy.resumePosition(0, 1_000_000))
    }

    @Test
    fun `короче 10 минут всегда с начала`() {
        assertNull(ResumePolicy.resumePosition(120_000, 240_000)) // песня 4 минуты, середина
        assertNull(ResumePolicy.resumePosition(300_000, 599_000))
        assertEquals(300_000L, ResumePolicy.resumePosition(300_000, 600_000))
    }
}