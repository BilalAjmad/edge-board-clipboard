package com.example

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val AUTH_TAG = "Auth"
private const val SILENT_SIGN_IN_TIMEOUT_MS = 4_000L

@Suppress("DiscouragedApi")
internal fun hasFirebaseConfig(context: Context): Boolean {
    return try {
        val appContext = context.applicationContext ?: context
        val resId = appContext.resources.getIdentifier("google_app_id", "string", appContext.packageName)
        resId != 0 && appContext.getString(resId).isNotBlank()
    } catch (_: Exception) {
        false
    }
}

@Suppress("DiscouragedApi")
internal fun resolveWebClientId(context: Context): String {
    return try {
        val appContext = context.applicationContext ?: context
        val resId = appContext.resources.getIdentifier("default_web_client_id", "string", appContext.packageName)
        if (resId != 0) appContext.getString(resId).trim() else ""
    } catch (_: Exception) {
        ""
    }
}

internal fun ensureFirebaseInitialized(context: Context): Boolean {
    return try {
        val appContext = context.applicationContext ?: context
        if (FirebaseApp.getApps(appContext).isNotEmpty()) {
            true
        } else if (!hasFirebaseConfig(appContext)) {
            Log.w(AUTH_TAG, "Firebase initialization skipped: google_app_id missing (ensure app/google-services.json is present).")
            false
        } else {
            FirebaseApp.initializeApp(appContext) != null
        }
    } catch (e: Exception) {
        Log.w(AUTH_TAG, "Firebase initialization unavailable: ${e.message}")
        false
    }
}

internal fun safeFirebaseAuth(context: Context? = null): FirebaseAuth? {
    if (context != null) {
        ensureFirebaseInitialized(context)
    }
    return try {
        Firebase.auth
    } catch (e: Exception) {
        Log.w(AUTH_TAG, "FirebaseAuth unavailable: ${e.message}")
        null
    }
}

internal fun safeCurrentUser(context: Context? = null): FirebaseUser? =
    safeFirebaseAuth(context)?.currentUser

internal fun safeAuthStateFlow(context: Context): Flow<FirebaseUser?> =
    safeFirebaseAuth(context)?.authStateFlow() ?: flowOf(null)

internal fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    trySend(currentUser)
    val listener = FirebaseAuth.AuthStateListener { auth ->
        trySend(auth.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

fun attemptAutoSignIn(
    context: Context,
    credentialManager: CredentialManager,
    onAuthSuccess: () -> Unit,
    onUnauthenticated: () -> Unit,
    scope: CoroutineScope
) {
    val auth = safeFirebaseAuth(context)
    if (auth == null) {
        onUnauthenticated()
        return
    }
    if (auth.currentUser != null) {
        onAuthSuccess()
        return
    }
    val clientId = resolveWebClientId(context)
    if (clientId.isBlank()) {
        onUnauthenticated()
        return
    }
    val activity = context.findActivity()
    if (activity == null || activity.isFinishing || activity.isDestroyed) {
        onUnauthenticated()
        return
    }
    val googleIdOption = GetGoogleIdOption.Builder()
        .setFilterByAuthorizedAccounts(true)
        .setServerClientId(clientId)
        .setAutoSelectEnabled(true)
        .build()
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(googleIdOption)
        .build()

    scope.launch {
        val signedIn = try {
            val response = withTimeoutOrNull(SILENT_SIGN_IN_TIMEOUT_MS) {
                credentialManager.getCredential(activity, request)
            }
            val cred = response?.credential
            if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                val authResult = auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
                authResult.user != null
            } else {
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        withContext(Dispatchers.Main.immediate) {
            if (signedIn) onAuthSuccess() else onUnauthenticated()
        }
    }
}

fun onGoogleSignInClicked(
    context: Context,
    credentialManager: CredentialManager,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    scope: CoroutineScope,
    onAuthCancelled: () -> Unit = {},
    onAccountAuthenticated: ((email: String?, isNewUser: Boolean) -> Unit)? = null
) {
    val auth = safeFirebaseAuth(context)
    if (auth == null) {
        val msg = if (!hasFirebaseConfig(context)) {
            "Google Sign-In requires google-services.json in the build. Tap Continue as Guest below to use SideLine Clip AI on this device."
        } else {
            "Authentication service is unavailable on this device. Tap Continue as Guest below to use SideLine Clip AI on this device."
        }
        onAuthError(msg)
        return
    }
    val clientId = resolveWebClientId(context)
    if (clientId.isBlank()) {
        onAuthError("Google Sign-In configuration missing: default_web_client_id not found.")
        return
    }
    val activity = context.findActivity()
    if (activity == null || activity.isFinishing || activity.isDestroyed) {
        onAuthError("Unable to launch Google Sign-In without an active screen.")
        return
    }

    val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    val primaryRequest = GetCredentialRequest.Builder()
        .addCredentialOption(signInOption)
        .build()

    scope.launch {
        try {
            val cred = try {
                credentialManager.getCredential(activity, primaryRequest).credential
            } catch (primaryError: GetCredentialCancellationException) {
                throw primaryError
            } catch (primaryError: GetCredentialException) {
                Log.w(AUTH_TAG, "Primary Sign-In sheet failed (${primaryError.type}); trying GetGoogleIdOption fallback.")
                val fallbackOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setAutoSelectEnabled(false)
                    .setServerClientId(clientId)
                    .build()
                val fallbackRequest = GetCredentialRequest.Builder()
                    .addCredentialOption(fallbackOption)
                    .build()
                credentialManager.getCredential(activity, fallbackRequest).credential
            }
            if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                val authResult = auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
                val signedInUser = authResult.user
                withContext(Dispatchers.Main.immediate) {
                    if (signedInUser != null) {
                        val isNewUser = authResult.additionalUserInfo?.isNewUser == true
                        onAccountAuthenticated?.invoke(signedInUser.email, isNewUser)
                        onAuthSuccess()
                    } else {
                        onAuthError("Google authentication succeeded, but no user session was returned.")
                    }
                }
            } else {
                withContext(Dispatchers.Main.immediate) {
                    onAuthError("Unexpected credential type returned.")
                }
            }
        } catch (e: GetCredentialCancellationException) {
            Log.w(AUTH_TAG, "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
            withContext(Dispatchers.Main.immediate) { onAuthCancelled() }
        } catch (e: NoCredentialException) {
            Log.w(AUTH_TAG, "No Google account available for Credential Manager: ${e.message}", e)
            withContext(Dispatchers.Main.immediate) {
                onAuthError("No Google account available. Add a Google account in device Settings or ensure Google Play Services is updated.")
            }
        } catch (e: GetCredentialUnsupportedException) {
            Log.w(AUTH_TAG, "Credential Manager unsupported on device: ${e.message}", e)
            withContext(Dispatchers.Main.immediate) {
                onAuthError("Google Sign-In is not supported by this device profile. Use Continue as Guest below.")
            }
        } catch (e: GetCredentialProviderConfigurationException) {
            Log.e(AUTH_TAG, "Credential Manager provider configuration issue: ${e.message}", e)
            withContext(Dispatchers.Main.immediate) {
                onAuthError("Google Play Services Credential provider is missing or outdated on this device.")
            }
        } catch (e: GoogleIdTokenParsingException) {
            Log.e(AUTH_TAG, "Failed parsing Google ID token: ${e.message}", e)
            withContext(Dispatchers.Main.immediate) {
                onAuthError("Could not verify Google ID token. Please try again.")
            }
        } catch (e: GetCredentialException) {
            Log.e(AUTH_TAG, "Credential Manager error (${e.type}): ${e.message}", e)
            withContext(Dispatchers.Main.immediate) {
                onAuthError(e.errorMessage?.toString() ?: e.localizedMessage ?: "Google Sign-In failed. Please try again.")
            }
        } catch (e: FirebaseAuthException) {
            Log.e(AUTH_TAG, "Firebase Auth error (${e.errorCode}): ${e.message}", e)
            val friendlyMessage = when (e.errorCode) {
                "ERROR_NETWORK_REQUEST_FAILED" -> "Network error while contacting Google Auth. Check your internet connection."
                "ERROR_USER_DISABLED" -> "This Google account has been disabled in Firebase Authentication."
                "ERROR_INVALID_CREDENTIAL" -> "Google credential expired or rejected. Please try signing in again."
                else -> e.localizedMessage ?: "Google Sign-In failed (${e.errorCode})."
            }
            withContext(Dispatchers.Main.immediate) { onAuthError(friendlyMessage) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(AUTH_TAG, "Google Sign-In failed", e)
            withContext(Dispatchers.Main.immediate) {
                onAuthError(e.localizedMessage ?: "Sign in failed. Please try again.")
            }
        }
    }
}

fun signOut(
    credentialManager: CredentialManager,
    scope: CoroutineScope,
    onSignOutComplete: () -> Unit = {}
) {
    scope.launch {
        withContext(NonCancellable) {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w(AUTH_TAG, "Failed to clear credential state: ${e.message}")
            } finally {
                try {
                    safeFirebaseAuth()?.signOut()
                } catch (e: Exception) {
                    Log.w(AUTH_TAG, "Failed to sign out FirebaseAuth: ${e.message}")
                }
                withContext(Dispatchers.Main.immediate) {
                    onSignOutComplete()
                }
            }
        }
    }
}
