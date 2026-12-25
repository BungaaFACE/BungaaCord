package com.bungaacord.android

import android.content.Context

object ReadStateStore {
    private const val PREFS_NAME = "bungaacord_read_state"
    private const val KEY_LAST_READ_ID = "last_read_id"

    fun lastReadId(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_LAST_READ_ID, 0)
    }

    fun setLastReadId(context: Context, lastReadId: Int) {
        if (lastReadId <= lastReadId(context)) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_LAST_READ_ID, lastReadId)
            .apply()
    }
}
