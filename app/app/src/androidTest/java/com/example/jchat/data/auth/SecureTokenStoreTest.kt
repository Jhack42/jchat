package com.example.jchat.data.auth

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecureTokenStoreTest {
    @Test
    fun savesSelectsAndRemovesAccountsIndependently() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = SecureTokenStore(context)
        val serverUrl = "https://${UUID.randomUUID()}.invalid"
        val firstToken = "first-token-${UUID.randomUUID()}"
        val secondToken = "second-token-${UUID.randomUUID()}"

        val first = store.saveAccount(
            serverUrl,
            AccountProfile("1", "first@example.com", "first", "First", "Account"),
            firstToken
        )
        val second = store.saveAccount(
            serverUrl,
            AccountProfile("2", "second@example.com", "second", "Second", "Account"),
            secondToken
        )

        assertNotEquals(first.id, second.id)
        assertEquals(2, store.accounts(serverUrl).size)
        assertEquals(secondToken, store.readToken(store.activeAccount(serverUrl)!!))
        store.selectAccount(serverUrl, first.id)
        assertEquals(firstToken, store.readToken(store.activeAccount(serverUrl)!!))

        store.removeAccount(first)

        assertNull(store.readToken(first))
        assertEquals(listOf(second.id), store.accounts(serverUrl).map { it.id })
        assertTrue(
            context.getSharedPreferences("jchat_auth", 0).all.values.none {
                it == firstToken || it == secondToken
            }
        )
    }
}
