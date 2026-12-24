package ua.com.programmer.pick.presentation.common

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

class FormattersTest {

    private val defaultLocale = Locale.getDefault()

    @Before
    fun setUp() = Locale.setDefault(Locale.forLanguageTag("uk-UA"))

    @After
    fun tearDown() = Locale.setDefault(defaultLocale)

    @Test
    fun `quantity keeps its fraction and drops trailing zeros`() {
        listOf(
            0.0 to "0",
            3.0 to "3",
            2.5 to "2,5",
            0.125 to "0,125",
            0.1 + 0.2 to "0,3",
            1250.0 to "1250",
        ).forEach { (value, expected) -> assertEquals(expected, formatQuantity(value)) }
    }
}
