package com.example.jchat.mlspoc.storage;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "mls_device_key")
public class DeviceKeyRow {
    @PrimaryKey
    @NonNull
    public String deviceId = "";
    @NonNull
    public byte[] publicKey = new byte[0];
    @NonNull
    public byte[] secretKey = new byte[0];

    public DeviceKeyRow() {}
}
