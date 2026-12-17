package me.weishu.kernelsu.ui.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 上传账号纯逻辑测试（审计 S-1）：输入校验只接受非空账号 + 非空口令，
 * 且 [UploadCredentials.Account] 的字符串表示绝不泄露口令。
 */
class UploadCredentialsTest {
    @Test
    fun validateRejectsBlankUserAndBlankPass() {
        assertEquals(UploadCredentials.ValidationError.EMPTY_USER, UploadCredentials.validate("", "secret"))
        assertEquals(UploadCredentials.ValidationError.EMPTY_USER, UploadCredentials.validate("   ", "secret"))
        assertEquals(UploadCredentials.ValidationError.EMPTY_PASS, UploadCredentials.validate("uploader", ""))
        assertEquals(UploadCredentials.ValidationError.EMPTY_PASS, UploadCredentials.validate("uploader", "   "))
        // 账号与口令都为空时优先报账号缺失，方便 UI 聚焦到第一个输入框。
        assertEquals(UploadCredentials.ValidationError.EMPTY_USER, UploadCredentials.validate("", ""))
    }

    @Test
    fun validateAcceptsNonBlankAccountAndPass() {
        assertNull(UploadCredentials.validate("uploader", "secret"))
        assertNull(UploadCredentials.validate(" uploader ", "secret"))
        assertNull(UploadCredentials.validate("上传用户", "口令"))
    }

    @Test
    fun accountToStringNeverRevealsPassword() {
        val account = UploadCredentials.Account("uploader", "test-password-value")
        val rendered = account.toString()
        assertTrue(rendered.contains("uploader"))
        assertFalse(rendered.contains("test-password-value"))
        assertTrue(rendered.contains("redacted"))
    }
}
