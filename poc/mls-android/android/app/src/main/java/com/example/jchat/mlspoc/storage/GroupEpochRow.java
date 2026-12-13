package com.example.jchat.mlspoc.storage;

import androidx.annotation.NonNull;
import androidx.room.Entity;

@Entity(
        tableName = "mls_group_epoch",
        primaryKeys = {"groupId", "epochId"}
)
public class GroupEpochRow {
    @NonNull
    public String groupId = "";
    @NonNull
    public String epochId = "";
    @NonNull
    public byte[] serializedState = new byte[0];

    public GroupEpochRow() {}
}
