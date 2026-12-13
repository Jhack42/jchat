package com.example.jchat.mlspoc

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.jchat.mlspoc.storage.DeviceKeyRow
import com.example.jchat.mlspoc.storage.PocDatabase
import com.example.jchat.mlspoc.storage.PocDatabaseFactory
import com.example.jchat.mlspoc.storage.RoomGroupStateStorage
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.jchat_mls_android_poc.PocClient
import uniffi.jchat_mls_android_poc.PocException
import uniffi.jchat_mls_android_poc.generateSigningKeyPair

@RunWith(AndroidJUnit4::class)
class MlsAndroidPocTest {
    @Test
    fun contactRequestMustBeAcceptedBeforeMlsSessionStarts() = runBlocking(Dispatchers.IO) {
        val context = targetContext()
        val bobDatabase = openCleanDatabase(context, "contact_rejected")
        val bobKeys = generateSigningKeyPair()
        bobDatabase.pocDao().saveDeviceKey(
            DeviceKeyRow().apply {
                deviceId = "bob"
                publicKey = bobKeys.publicKey
                secretKey = bobKeys.secretKey
            },
        )
        val bob = PocClient(
            "bob".toByteArray(),
            bobKeys,
            RoomGroupStateStorage(bobDatabase),
        )
        val rejected = ContactRequestGate().apply { reject() }
        var keyPackageGenerated = false

        assertThrows(IllegalStateException::class.java) {
            rejected.startConversation {
                keyPackageGenerated = true
                bob.generateKeyPackage()
            }
        }
        assertFalse(keyPackageGenerated)
        assertEquals(0, bobDatabase.pocDao().groupStateCount())

        bob.close()
        bobDatabase.close()
    }

    @Test
    fun twoAndroidClientsExchangeMessagesAndRecoverMlsState() = runBlocking(Dispatchers.IO) {
        val context = targetContext()
        val aliceDatabase = openCleanDatabase(context, "alice")
        val bobDatabase = openCleanDatabase(context, "bob")
        val charlieDatabase = openCleanDatabase(context, "charlie")
        val aliceKeys = generateSigningKeyPair()
        val bobKeys = generateSigningKeyPair()
        val charlieKeys = generateSigningKeyPair()
        val aliceStorage = RoomGroupStateStorage(aliceDatabase)
        val bobStorage = RoomGroupStateStorage(bobDatabase)
        val charlieStorage = RoomGroupStateStorage(charlieDatabase)

        aliceDatabase.pocDao().saveDeviceKey(
            DeviceKeyRow().apply {
                deviceId = "alice-device"
                publicKey = aliceKeys.publicKey
                secretKey = aliceKeys.secretKey
            },
        )
        bobDatabase.pocDao().saveDeviceKey(
            DeviceKeyRow().apply {
                deviceId = "bob-device"
                publicKey = bobKeys.publicKey
                secretKey = bobKeys.secretKey
            },
        )
        charlieDatabase.pocDao().saveDeviceKey(
            DeviceKeyRow().apply {
                deviceId = "charlie-device"
                publicKey = charlieKeys.publicKey
                secretKey = charlieKeys.secretKey
            },
        )

        val alice = PocClient("alice-device".toByteArray(), aliceKeys, aliceStorage)
        val bob = PocClient("bob-device".toByteArray(), bobKeys, bobStorage)
        val charlie = PocClient("charlie-device".toByteArray(), charlieKeys, charlieStorage)
        val request = ContactRequestGate()
        val groupId = UUID.randomUUID().toString().toByteArray()
        var groupCreatedBeforeAcceptance = false
        assertThrows(IllegalStateException::class.java) {
            request.startConversation {
                groupCreatedBeforeAcceptance = true
                alice.createGroup(groupId)
            }
        }
        assertFalse(groupCreatedBeforeAcceptance)

        request.accept()
        val bobKeyPackage = request.startConversation { bob.generateKeyPackage() }
        val aliceGroup = alice.createGroup(groupId)
        val addedBob = aliceGroup.addMember(bobKeyPackage)
        val bobGroup = bob.joinGroup(addedBob.welcome)
        val message = "MLS message from Android A".toByteArray()
        val ciphertext = aliceGroup.encrypt(message)
        assertFalse(ciphertext.toString(Charsets.ISO_8859_1).contains("MLS message from Android A"))
        assertArrayEquals(message, bobGroup.process(ciphertext).plaintext)

        val unauthorizedGroup = charlie.createGroup(groupId)
        assertThrows(PocException::class.java) {
            unauthorizedGroup.process(ciphertext)
        }

        aliceGroup.writeToStorage()
        bobGroup.writeToStorage()
        aliceGroup.close()
        bobGroup.close()
        alice.close()
        bob.close()
        aliceDatabase.close()
        bobDatabase.close()

        val reopenedAliceDatabase = PocDatabaseFactory.open(context, "alice")
        val reopenedBobDatabase = PocDatabaseFactory.open(context, "bob")
        val reopenedAliceStorage = RoomGroupStateStorage(reopenedAliceDatabase)
        val reopenedBobStorage = RoomGroupStateStorage(reopenedBobDatabase)
        val recoveredAliceKey = reopenedAliceDatabase.pocDao().deviceKey("alice-device")!!
        val recoveredBobKey = reopenedBobDatabase.pocDao().deviceKey("bob-device")!!
        val recoveredAlice = PocClient(
            "alice-device".toByteArray(),
            uniffi.jchat_mls_android_poc.SigningKeyPair(
                recoveredAliceKey.publicKey,
                recoveredAliceKey.secretKey,
            ),
            reopenedAliceStorage,
        )
        val recoveredBob = PocClient(
            "bob-device".toByteArray(),
            uniffi.jchat_mls_android_poc.SigningKeyPair(
                recoveredBobKey.publicKey,
                recoveredBobKey.secretKey,
            ),
            reopenedBobStorage,
        )
        val aliceReloadedGroup = recoveredAlice.loadGroup(groupId)
        val bobReloadedGroup = recoveredBob.loadGroup(groupId)
        val afterRestart = "Recovered after closing MLS clients".toByteArray()
        assertArrayEquals(afterRestart, bobReloadedGroup.process(aliceReloadedGroup.encrypt(afterRestart)).plaintext)

        val addCharlie = aliceReloadedGroup.addMember(charlie.generateKeyPackage())
        bobReloadedGroup.process(addCharlie.commit)
        val charlieGroup = charlie.joinGroup(addCharlie.welcome)
        val removalCommit = aliceReloadedGroup.removeMember("charlie-device".toByteArray())
        bobReloadedGroup.process(removalCommit)
        assertTrue(charlieGroup.process(removalCommit).removed)
        assertThrows(PocException::class.java) {
            charlieGroup.process(aliceReloadedGroup.encrypt("after removal".toByteArray()))
        }

        val aliceFile = context.getDatabasePath("alice.db")
        assertEncryptedSqlCipherFile(aliceFile)

        unauthorizedGroup.close()
        charlieGroup.close()
        aliceReloadedGroup.close()
        bobReloadedGroup.close()
        recoveredAlice.close()
        recoveredBob.close()
        charlie.close()
        reopenedAliceDatabase.close()
        reopenedBobDatabase.close()
        charlieDatabase.close()
    }

    private fun targetContext(): Context =
        InstrumentationRegistry.getInstrumentation().targetContext

    private fun openCleanDatabase(context: Context, name: String): PocDatabase {
        context.deleteDatabase("$name.db")
        return PocDatabaseFactory.open(context, name)
    }

    private fun assertEncryptedSqlCipherFile(file: File) {
        assertTrue(file.exists())
        assertTrue(file.length() > 0)
        val header = file.readBytes().copyOfRange(0, minOf(15, file.length().toInt()))
        assertFalse(header.contentEquals("SQLite format 3".toByteArray()))
    }

    private class ContactRequestGate {
        private enum class State { PENDING, ACCEPTED, REJECTED }

        private var state = State.PENDING

        fun accept() {
            check(state == State.PENDING)
            state = State.ACCEPTED
        }

        fun reject() {
            check(state == State.PENDING)
            state = State.REJECTED
        }

        fun <T> startConversation(start: () -> T): T {
            check(state == State.ACCEPTED) { "Contact request must be accepted first" }
            return start()
        }
    }
}
