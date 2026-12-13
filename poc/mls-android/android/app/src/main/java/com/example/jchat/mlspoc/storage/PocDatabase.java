package com.example.jchat.mlspoc.storage;

import androidx.room.Database;
import androidx.room.RoomDatabase;

@Database(
        entities = {GroupStateRow.class, GroupEpochRow.class, DeviceKeyRow.class},
        version = 1,
        exportSchema = false
)
public abstract class PocDatabase extends RoomDatabase {
    public abstract PocDao pocDao();
}
