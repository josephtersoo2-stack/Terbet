package com.terbet.core.network

import com.terbet.core.security.Sha256Util
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdateManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun acceptsMatchingApkSha256AndRetainsFile() {
        val apkBytes = "PK\u0003\u0004terbet-signed-release-payload".toByteArray()
        val apkFile = tempFolder.newFile("terbet_valid.apk").apply { writeBytes(apkBytes) }
        val expectedSha = Sha256Util.hex(apkBytes)

        val verified = AppUpdateManager.verifyOrDeleteApk(apkFile, expectedSha)
        assertTrue(verified)
        assertTrue(apkFile.exists())
    }

    @Test
    fun rejectsTamperedApkAndDeletesFileImmediately() {
        val originalBytes = "PK\u0003\u0004terbet-signed-release-payload".toByteArray()
        val tamperedBytes = "PK\u0003\u0004terbet-TAMPERED-release-payload".toByteArray()
        val apkFile = tempFolder.newFile("terbet_tampered.apk").apply { writeBytes(tamperedBytes) }
        val expectedSha = Sha256Util.hex(originalBytes)

        val verified = AppUpdateManager.verifyOrDeleteApk(apkFile, expectedSha)
        assertFalse(verified)
        assertFalse("Tampered APK file must be deleted on SHA-256 mismatch", apkFile.exists())
    }
}
