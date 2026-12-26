package app.mcleaner.core.policy

import org.junit.Assert.assertEquals
import org.junit.Test

class AppDependenciesTest {
    private val dump = """
        |    packageList={com.google.android.apps.maps}
        |    packageDependencies={app.revanced.android.gms}
        |    packageList={app.revanced.android.gms}
        |    packageDependencies={app.revanced.android.gms}
        |    packageList={ru.yandex.weatherplugin}
        |    packageList={app.morphe.android.youtube, com.example.helper}
        |    packageDependencies={app.revanced.android.gms, com.android.webview}
    """.trimMargin()

    @Test
    fun `who needs whom, an app never itself`() {
        assertEquals(
            mapOf(
                "app.revanced.android.gms" to setOf("com.google.android.apps.maps", "app.morphe.android.youtube", "com.example.helper"),
                "com.android.webview" to setOf("app.morphe.android.youtube", "com.example.helper"),
            ),
            AppDependencies.parse(dump),
        )
        assertEquals(emptyMap<String, Set<String>>(), AppDependencies.parse(""))
    }
}
