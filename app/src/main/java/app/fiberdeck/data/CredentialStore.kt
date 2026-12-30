package app.fiberdeck.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class RouterProfile(
    val id: String,
    val name: String,
    val host: String,
    val username: String,
    val password: String,
)

/**
 * Stores router profiles with the password encrypted by an AES-GCM key that
 * never leaves the Android Keystore. Plaintext passwords exist only in
 * memory while the app runs. Backups are disabled in the manifest so the
 * ciphertext never leaves the phone either.
 */
class CredentialStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun profiles(): List<RouterProfile> {
        val ids = prefs.getString(KEY_IDS, "")!!.split(',').filter { it.isNotBlank() }
        return ids.mapNotNull { load(it) }
    }

    fun save(profile: RouterProfile) {
        val (iv, cipherText) = encrypt(profile.password)
        prefs.edit()
            .putString("name_${profile.id}", profile.name)
            .putString("host_${profile.id}", profile.host)
            .putString("user_${profile.id}", profile.username)
            .putString("iv_${profile.id}", Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString("pw_${profile.id}", Base64.encodeToString(cipherText, Base64.NO_WRAP))
            .apply()
        val ids = prefs.getString(KEY_IDS, "")!!.split(',').filter { it.isNotBlank() }.toMutableList()
        if (profile.id !in ids) {
            ids.add(profile.id)
            prefs.edit().putString(KEY_IDS, ids.joinToString(",")).apply()
        }
        prefs.edit().putString(KEY_LAST, profile.id).apply()
    }

    /** Persisted identified panel pages per profile (paths only). */
    fun identifiedPages(profileId: String): Map<String, String> =
        prefs.getString("pages_$profileId", null)
            ?.split('\n')?.mapNotNull { line ->
                val i = line.indexOf('=')
                if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
            }?.toMap() ?: emptyMap()

    fun saveIdentifiedPages(profileId: String, pages: Map<String, String>) {
        prefs.edit().putString(
            "pages_$profileId",
            pages.entries.joinToString("\n") { "${it.key}=${it.value}" },
        ).apply()
    }

    fun lastProfile(): RouterProfile? =
        prefs.getString(KEY_LAST, null)?.let { load(it) } ?: profiles().firstOrNull()

    fun delete(id: String) {
        val ids = prefs.getString(KEY_IDS, "")!!.split(',').filter { it.isNotBlank() && it != id }
        prefs.edit()
            .remove("name_$id").remove("host_$id").remove("user_$id")
            .remove("iv_$id").remove("pw_$id")
            .putString(KEY_IDS, ids.joinToString(","))
            .apply()
        if (prefs.getString(KEY_LAST, null) == id) {
            prefs.edit().remove(KEY_LAST).apply()
        }
    }

    private fun load(id: String): RouterProfile? {
        val host = prefs.getString("host_$id", null) ?: return null
        val user = prefs.getString("user_$id", null) ?: return null
        val iv = prefs.getString("iv_$id", null) ?: return null
        val pw = prefs.getString("pw_$id", null) ?: return null
        val password = runCatching {
            decrypt(Base64.decode(iv, Base64.NO_WRAP), Base64.decode(pw, Base64.NO_WRAP))
        }.getOrNull() ?: return null
        return RouterProfile(
            id = id,
            name = prefs.getString("name_$id", null) ?: host,
            host = host,
            username = user,
            password = password,
        )
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        return cipher.iv to cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
    }

    private fun decrypt(iv: ByteArray, cipherText: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }

    companion object {
        private const val PREFS = "fiberdeck_profiles"
        private const val KEY_IDS = "profile_ids"
        private const val KEY_LAST = "last_profile"
        private const val KEY_ALIAS = "fiberdeck_credential_key"
        private const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
