package app.mcleaner.data

import app.mcleaner.core.i18n.Lang
import app.mcleaner.core.i18n.Language
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SharePageTest {
    @After
    fun reset() {
        Lang.current = Language.RU
    }

    private fun page(language: Language): String {
        Lang.current = language
        return LogShareServer.page(LogShareServer.file(File("report.txt"), "MCleaner"))
    }

    @Test
    fun `the page on the phone follows the app's language`() {
        val ar = page(Language.AR)
        assertTrue(ar, ar.contains("""<html lang="ar" dir="rtl">""") && ar.contains("تنزيل report.txt") && ar.contains("رمز QR"))
        assertFalse(ar, ar.contains(Regex("[А-Яа-я]")))
        val en = page(Language.EN)
        assertTrue(en, en.contains("""<html lang="en" dir="ltr">""") && en.contains("Download report.txt"))
        assertFalse(en, en.contains(Regex("[А-Яа-я]")))
        assertTrue(page(Language.RU).contains("Скачать report.txt"))
    }
}
