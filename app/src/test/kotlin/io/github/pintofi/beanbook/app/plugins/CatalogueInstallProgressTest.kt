package io.github.pintofi.beanbook.app.plugins

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogueInstallProgressTest {

    @Test fun `a download with a declared length reports its share`() {
        val progress = CatalogueInstallProgress(
            stage = InstallStage.INSTALLING_PACKAGES,
            item = "pyyaml",
            index = 1,
            count = 1,
            doneBytes = 256,
            totalBytes = 1024,
        )

        assertEquals(0.25f, progress.fraction!!, 0.0001f)
    }

    @Test fun `a length the server did not declare leaves no fraction to show`() {
        val progress = CatalogueInstallProgress(doneBytes = 2048, totalBytes = 0)

        assertNull(progress.fraction)
    }

    @Test fun `bytes past the declared length do not read as more than finished`() {
        val sent = CatalogueInstallProgress(doneBytes = 1500, totalBytes = 1000)
        val empty = CatalogueInstallProgress(doneBytes = 0, totalBytes = 1000)

        assertEquals(1f, sent.fraction!!, 0f)
        assertEquals(0f, empty.fraction!!, 0f)
    }
}