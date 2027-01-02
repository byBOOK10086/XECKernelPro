package me.weishu.kernelsu.core

import android.annotation.SuppressLint
import android.content.SharedPreferences

@SuppressLint("ApplySharedPref", "UseKtx")
fun SharedPreferences.editAndCommit(action: SharedPreferences.Editor.() -> Unit): Boolean =
    edit().apply(action).commit()
