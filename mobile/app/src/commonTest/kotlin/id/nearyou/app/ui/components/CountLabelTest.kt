package id.nearyou.app.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals

class CountLabelTest {
    @Test
    fun `counts group by thousands with a dot`() {
        assertEquals("0", groupedCount(0))
        assertEquals("128", groupedCount(128))
        assertEquals("999", groupedCount(999))
        assertEquals("1.000", groupedCount(1000))
        assertEquals("1.204", groupedCount(1204))
        assertEquals("12.040", groupedCount(12040))
        assertEquals("1.250.000", groupedCount(1250000))
        assertEquals("-1.204", groupedCount(-1204))
    }
}
