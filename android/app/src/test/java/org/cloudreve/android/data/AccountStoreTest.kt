package org.cloudreve.android.data

import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AccountStoreTest {

    @Test
    fun normalizeEndpointUsesHttpForLocalAndHttpsForPublic() {
        assertEquals("http://10.0.0.10:5212", normalizeEndpointUrl("10.0.0.10:5212/"))
        assertEquals("http://192.168.0.50:8080", normalizeEndpointUrl(" 192.168.0.50:8080 "))
        assertEquals("http://100.77.10.2:5212", normalizeEndpointUrl("100.77.10.2:5212"))
        assertEquals("http://nas.local:5212", normalizeEndpointUrl("nas.local:5212"))
        assertEquals("https://cloud.example.com", normalizeEndpointUrl("cloud.example.com/"))
        assertEquals("https://10.0.0.10:8443", normalizeEndpointUrl("https://10.0.0.10:8443/"))
    }

    @Test
    fun sanitizeAlternatesRemovesDuplicatesAndPrimary() {
        val clean = sanitizeAlternateUrls(
            primaryUrl = "https://cloud.example.com/",
            rawAlternates = listOf(
                "https://cloud.example.com",
                "10.0.0.10:5212",
                "http://10.0.0.10:5212/",
                "",
                "100.77.51.73:5212",
            ),
        )
        assertEquals(listOf("http://10.0.0.10:5212", "http://100.77.51.73:5212"), clean)
    }

    @Test
    fun migratesLegacySingleSessionWithoutLosingTokens() {
        val legacy = preferencesOf(
            stringPreferencesKey("server_url") to "https://cloud.example.com/",
            stringPreferencesKey("access_token") to "acc-tok",
            stringPreferencesKey("refresh_token") to "ref-tok",
            longPreferencesKey("access_expires_at") to 123456L,
            stringPreferencesKey("user_email") to "user@example.com",
            stringPreferencesKey("user_nick") to "Tomas",
            stringPreferencesKey("user_id") to "uid-1",
        )
        val migrated = AccountStore.buildMigratedAccount(legacy)
        assertNotNull(migrated)
        assertEquals(AccountStore.DEFAULT_ACCOUNT_ID, migrated!!.id)
        assertEquals("https://cloud.example.com", migrated.primaryUrl)
        assertEquals("cloud.example.com", migrated.label)
        assertEquals("acc-tok", migrated.accessToken)
        assertEquals("ref-tok", migrated.refreshToken)
        assertEquals(123456L, migrated.accessExpiresAt)
        assertEquals("user@example.com", migrated.userEmail)
        assertEquals("Tomas", migrated.userNick)
        assertEquals("uid-1", migrated.userId)
    }

    @Test
    fun returnsNullMigrationWhenLegacySignedOut() {
        val legacy = preferencesOf(
            stringPreferencesKey("server_url") to "https://cloud.example.com",
        )
        assertNull(AccountStore.buildMigratedAccount(legacy))
    }
}
