package com.example.jchat.mlspoc.storage

import android.content.Context
import androidx.room.Room
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

object PocDatabaseFactory {
    fun open(context: Context, name: String): PocDatabase {
        System.loadLibrary("sqlcipher")
        val file = context.getDatabasePath("$name.db")
        val passphrase = DatabaseKey.get(context, name)
        return Room.databaseBuilder(context, PocDatabase::class.java, file.absolutePath)
            .openHelperFactory(SupportOpenHelperFactory(passphrase))
            .build()
    }
}
