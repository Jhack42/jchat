package com.example.jchat.mlspoc.storage

import uniffi.jchat_mls_android_poc.GroupStateStorage
import uniffi.jchat_mls_android_poc.StoredEpoch

class RoomGroupStateStorage(
    private val database: PocDatabase,
) : GroupStateStorage {
    override fun state(groupId: ByteArray): ByteArray? =
        database.pocDao().state(groupId.toHex())

    override fun epoch(groupId: ByteArray, epochId: ULong): ByteArray? =
        database.pocDao().epoch(groupId.toHex(), epochId.toEpochKey())

    override fun write(
        groupId: ByteArray,
        groupState: ByteArray,
        epochInserts: List<StoredEpoch>,
        epochUpdates: List<StoredEpoch>,
    ) {
        val groupIdKey = groupId.toHex()
        database.runInTransaction {
            val dao = database.pocDao()
            dao.upsertState(
                GroupStateRow().apply {
                    this.groupId = groupIdKey
                    serializedState = groupState
                },
            )
            val epochs = (epochInserts + epochUpdates).map { epoch ->
                GroupEpochRow().apply {
                    this.groupId = groupIdKey
                    epochId = epoch.id.toEpochKey()
                    serializedState = epoch.data
                }
            }
            if (epochs.isNotEmpty()) {
                dao.upsertEpochs(epochs)
            }
        }
    }

    override fun maxEpochId(groupId: ByteArray): ULong? =
        database.pocDao().maxEpochId(groupId.toHex())?.toULong(16)

    private fun ByteArray.toHex(): String =
        joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun ULong.toEpochKey(): String =
        toString(16).padStart(16, '0')
}
