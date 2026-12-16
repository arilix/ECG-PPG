package com.example.myapplication.data

import android.app.Activity
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.myapplication.BuildConfig
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential

/**
 * "Masuk dengan Google" lewat Credential Manager. Hanya mengambil nama dan email untuk ditampilkan;
 * belum ada akses Google Drive. Butuh OAuth client (lihat doc/LOGIN_GOOGLE.md).
 */
object GoogleAuth {
    val isConfigured: Boolean get() = BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotEmpty()

    /** [onResult] dipanggil di main thread; error = pesan untuk pengguna (null bila dibatalkan). */
    fun signIn(activity: Activity, onResult: (name: String?, email: String?, error: String?) -> Unit) {
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build())
            .build()
        CredentialManager.create(activity).getCredentialAsync(
            activity, request, CancellationSignal(), ContextCompat.getMainExecutor(activity),
            object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onResult(result: GetCredentialResponse) = handle(result.credential, onResult)
                override fun onError(e: GetCredentialException) = onResult(
                    null, null,
                    when (e) {
                        is GetCredentialCancellationException -> null
                        is NoCredentialException -> "Belum ada akun Google di ponsel. Tambahkan lewat Setelan Android."
                        else -> "Gagal masuk: ${e.errorMessage ?: e.type}"
                    },
                )
            },
        )
    }

    private fun handle(c: Credential, onResult: (String?, String?, String?) -> Unit) {
        if (c is CustomCredential && c.type.startsWith(GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)) {
            runCatching { GoogleIdTokenCredential.createFrom(c.data) }
                .onSuccess { onResult(it.displayName, it.id, null) }
                .onFailure { onResult(null, null, "Balasan Google tidak dapat dibaca.") }
        } else onResult(null, null, "Jenis kredensial tidak dikenal.")
    }

    /** Lupakan akun terpilih agar pemilih akun muncul lagi pada login berikutnya. */
    fun signOut(activity: Activity) {
        CredentialManager.create(activity).clearCredentialStateAsync(
            ClearCredentialStateRequest(), CancellationSignal(), ContextCompat.getMainExecutor(activity),
            object : CredentialManagerCallback<Void?, ClearCredentialException> {
                override fun onResult(result: Void?) {}
                override fun onError(e: ClearCredentialException) {}
            },
        )
    }
}
