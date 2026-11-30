package com.airlink.transfer.remote.auth

import android.content.Context
import android.os.Build
import com.airlink.transfer.remote.model.awaitResult
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import java.util.UUID

class FirebaseAuthRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)

    fun isFirebaseConfigured(): Boolean {
        return try {
            FirebaseApp.getApps(context).isNotEmpty() || FirebaseApp.initializeApp(context) != null
        } catch (_: Exception) {
            false
        }
    }

    private fun authOrNull(): FirebaseAuth? {
        if (!isFirebaseConfigured()) return null
        return runCatching { FirebaseAuth.getInstance() }.getOrNull()
    }

    fun getOrCreateDeviceId(): String {
        val existing = prefs.getString("local_device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val modelSlug = Build.MODEL.replace(Regex("[^a-zA-Z0-9]"), "").take(12).ifBlank { "Android" }
        val created = "${modelSlug}-${UUID.randomUUID().toString().take(8)}"
        prefs.edit().putString("local_device_id", created).apply()
        return created
    }

    fun currentUid(): String? = authOrNull()?.currentUser?.uid

    fun currentEmail(): String? = authOrNull()?.currentUser?.email

    fun isSignedIn(): Boolean = authOrNull()?.currentUser != null

    suspend fun signIn(email: String, password: String): Result<String> {
        val auth = authOrNull()
            ?: return Result.failure(IllegalStateException("Firebase google-services.json is not configured."))
        return try {
            val res = auth.signInWithEmailAndPassword(email.trim(), password).awaitResult()
            val uid = res.user?.uid ?: error("Missing user ID")
            Result.success(uid)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun signUp(email: String, password: String): Result<String> {
        val auth = authOrNull()
            ?: return Result.failure(IllegalStateException("Firebase google-services.json is not configured."))
        return try {
            val res = auth.createUserWithEmailAndPassword(email.trim(), password).awaitResult()
            val uid = res.user?.uid ?: error("Missing user ID")
            Result.success(uid)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getIdToken(forceRefresh: Boolean = false): String? {
        val user = authOrNull()?.currentUser ?: return null
        return runCatching { user.getIdToken(forceRefresh).awaitResult().token }.getOrNull()
    }

    fun signOut() {
        authOrNull()?.signOut()
    }
}
