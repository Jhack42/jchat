package com.example.jchat.mlspoc.storage;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import java.util.List;

@Dao
public interface PocDao {
    @Query("SELECT serializedState FROM mls_group_state WHERE groupId = :groupId")
    byte[] state(String groupId);

    @Query(
            "SELECT serializedState FROM mls_group_epoch " +
                    "WHERE groupId = :groupId AND epochId = :epochId"
    )
    byte[] epoch(String groupId, String epochId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertState(GroupStateRow row);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertEpochs(List<GroupEpochRow> rows);

    @Query("SELECT MAX(epochId) FROM mls_group_epoch WHERE groupId = :groupId")
    String maxEpochId(String groupId);

    @Query("SELECT COUNT(*) FROM mls_group_state")
    int groupStateCount();

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void saveDeviceKey(DeviceKeyRow row);

    @Query("SELECT * FROM mls_device_key WHERE deviceId = :deviceId")
    DeviceKeyRow deviceKey(String deviceId);
}
