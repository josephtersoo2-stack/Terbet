package com.terbet.adapter

import com.terbet.core.security.Sha256Util
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaSelectorVerifierTest {

    @Test
    fun acceptsValidSha256SignedPayload() {
        val payload = """{"version":"v2.5","providers":{"FOOTBALL_COM":{"balance":".bal","multiplier":".mult","betInput":"#stake"}}}"""
        val validDigest = Sha256Util.hex(payload)

        val result = OtaSelectorVerifier.verifyAndParse(payload, validDigest)
        assertTrue(result is OtaVerificationResult.Valid)
        val valid = result as OtaVerificationResult.Valid
        assertEquals("v2.5", valid.parsed.version)
        assertEquals(".bal", valid.parsed.providers["FOOTBALL_COM"]?.balance)
    }

    @Test
    fun rejectsTamperedPayloadWithMismatchedSha256() {
        val original = """{"version":"v2.5","providers":{"FOOTBALL_COM":{"balance":".bal"}}}"""
        val tampered = """{"version":"v2.5","providers":{"FOOTBALL_COM":{"balance":".evil"}}}"""
        val originalDigest = Sha256Util.hex(original)

        val result = OtaSelectorVerifier.verifyAndParse(tampered, originalDigest)
        assertTrue(result is OtaVerificationResult.Rejected)
    }
}
