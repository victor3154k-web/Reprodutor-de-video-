package com.example

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChromeIntentHelperTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun preservesContentUriUntouched() {
        val original = Uri.parse("content://media/external/video/media/123")
        val resolved = ChromeIntentHelper.ensureContentUri(context, original)
        assertEquals(original, resolved)
    }

    @Test
    fun convertsLocalFileUriToFileProviderContentUri() {
        val videoFile = File(context.cacheDir, "clipe.shhshs").apply {
            writeBytes(byteArrayOf(0, 0, 0, 0x18))
        }
        try {
            val contentUri = ChromeIntentHelper.ensureContentUri(context, Uri.fromFile(videoFile))
            assertNotNull(contentUri)
            assertEquals("content", contentUri?.scheme)
            assertEquals("${context.packageName}.fileprovider", contentUri?.authority)
        } finally {
            videoFile.delete()
        }
    }

    @Test
    fun returnsNullForMissingFileOrUnsupportedScheme() {
        val missing = Uri.fromFile(File(context.cacheDir, "nao_existe.mp4"))
        assertNull(ChromeIntentHelper.ensureContentUri(context, missing))
        assertNull(ChromeIntentHelper.ensureContentUri(context, Uri.parse("https://example.com/v.mp4")))
    }

    @Test
    fun normalizesGenericMimeTypesToDetectedVideoMime() {
        assertEquals(
            "video/mp4",
            ChromeIntentHelper.normalizeVideoMimeType(
                hintMimeType = "application/octet-stream",
                detectedMimeType = "video/mp4",
                resolverMimeType = "application/octet-stream",
                extensionMimeType = null
            )
        )
        assertEquals(
            "video/x-matroska",
            ChromeIntentHelper.normalizeVideoMimeType(
                hintMimeType = "*/*",
                detectedMimeType = null,
                resolverMimeType = "video/x-matroska",
                extensionMimeType = null
            )
        )
        assertEquals(
            "video/mp4",
            ChromeIntentHelper.normalizeVideoMimeType(null, null, null, null)
        )
    }

    @Test
    fun buildsExplicitChromeIntentDispatcherWithContentReadGrant() {
        val contentUri = Uri.parse("content://com.example.fileprovider/app_cache/clipe.shhshs")
        val intent = ChromeIntentHelper.buildDispatcherIntent(contentUri, "video/mp4")

        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(contentUri, intent.data)
        assertEquals("video/mp4", intent.type)
        assertEquals(
            ComponentName(
                ChromeIntentHelper.CHROME_PACKAGE,
                ChromeIntentHelper.CHROME_INTENT_DISPATCHER
            ),
            intent.component
        )
        assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertEquals(contentUri, intent.clipData?.getItemAt(0)?.uri)
        assertTrue(intent.hasCategory(Intent.CATEGORY_DEFAULT))
    }

    @Test
    fun buildsPackageScopedFallbackIntentWithContentReadGrant() {
        val contentUri = Uri.parse("content://media/external/video/media/9")
        val intent = ChromeIntentHelper.buildPackageIntent(contentUri, "video/webm")

        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(ChromeIntentHelper.CHROME_PACKAGE, intent.`package`)
        assertNull(intent.component)
        assertEquals("video/webm", intent.type)
        assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    }
}
