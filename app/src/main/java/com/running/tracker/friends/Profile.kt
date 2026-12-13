package com.running.tracker.friends

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** This phone's identity for friends: a random ID (created once) and a display name. */
object Profile {
    private lateinit var prefs: SharedPreferences
    private val _name = MutableStateFlow("")
    val name: StateFlow<String> = _name.asStateFlow()

    lateinit var id: String
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        id = prefs.getString("id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("id", it).apply()
        }
        _name.value = prefs.getString("name", "") ?: ""
    }

    fun setName(value: String) {
        val clean = value.trim().take(40)
        _name.value = clean
        prefs.edit().putString("name", clean).apply()
    }

    /** Content of this phone's QR code / friend link. */
    fun friendCode(): String = friendLink(id, _name.value)

    /** Link sent to ask a friend for their activities. */
    fun requestLink(): String =
        Uri.Builder().scheme("running").authority("request")
            .appendQueryParameter("v", "1")
            .appendQueryParameter("id", id)
            .appendQueryParameter("name", _name.value)
            .build().toString()

    private fun friendLink(id: String, name: String): String =
        Uri.Builder().scheme("running").authority("friend")
            .appendQueryParameter("v", "1")
            .appendQueryParameter("id", id)
            .appendQueryParameter("name", name)
            .build().toString()

    /** A friend's identity read from a QR code or link (running://friend or running://request). */
    data class Identity(val id: String, val name: String)

    fun parse(text: String): Identity? = runCatching {
        val uri = Uri.parse(text.trim())
        if (uri.scheme != "running" || (uri.host != "friend" && uri.host != "request")) return null
        val id = uri.getQueryParameter("id")?.takeIf { it.length in 8..64 } ?: return null
        val name = uri.getQueryParameter("name")?.trim()?.take(40)?.ifEmpty { null } ?: "Friend"
        Identity(id, name)
    }.getOrNull()
}
