package com.example.jchat.mlspoc.storage;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "mls_group_state")
public class GroupStateRow {
    @PrimaryKey
    @NonNull
    public String groupId = "";
    @NonNull
    public byte[] serializedState = new byte[0];

    public GroupStateRow() {}
}
