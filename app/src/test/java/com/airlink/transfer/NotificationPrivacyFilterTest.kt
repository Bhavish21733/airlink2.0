package com.airlink.transfer

import com.airlink.transfer.data.NotificationPrivacyConfig
import com.airlink.transfer.data.NotificationPrivacyFilter
import com.airlink.transfer.model.SyncedNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationPrivacyFilterTest {

    private val sample = SyncedNotification(
        app = "BankApp",
        title = "OTP Code",
        text = "Your OTP is 482910",
        timestamp = 1700000000000L,
        packageName = "com.example.bank"
    )

    @Test
    fun `notification sync defaults to opt-in disabled before explicit user consent`() {
        assertFalse(NotificationPrivacyConfig().syncEnabled)
    }

    @Test
    fun `drops notifications when sync is disabled`() {
        val out = NotificationPrivacyFilter.filterForRemote(
            sample,
            NotificationPrivacyConfig(syncEnabled = false)
        )
        assertNull(out)
    }

    @Test
    fun `drops notifications from excluded package`() {
        val out = NotificationPrivacyFilter.filterForRemote(
            sample,
            NotificationPrivacyConfig(syncEnabled = true, excludedPackages = setOf("com.example.bank"))
        )
        assertNull(out)
    }

    @Test
    fun `redacts body when privacy mode is enabled`() {
        val out = NotificationPrivacyFilter.filterForRemote(
            sample,
            NotificationPrivacyConfig(syncEnabled = true, hideSensitiveBody = true)
        )
        assertNotNull(out)
        assertEquals("OTP Code", out?.title)
        assertEquals("Hidden by notification privacy setting", out?.text)
    }
}
