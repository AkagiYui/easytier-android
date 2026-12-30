package io.github.akagiyui.easytier.model

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The UI is the only writer. A process lock also serializes first-key generation and atomic reads.
 */
class Vault(context: Context) {
    private val dir = context.noBackupFilesDir
    private val file = AtomicFile(File(dir, "networks.v1"))
    private val alias = "easytier.networks.v1"

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let {
            return it
        }
        check(create) { "配置密钥不可用" }
        val spec =
            KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    private fun <T> locked(action: () -> T): T =
        synchronized(Vault::class.java) {
            RandomAccessFile(File(dir, "store.lock"), "rw").use { handle ->
                handle.channel.lock().use { action() }
            }
        }

    fun read(): Settings = locked {
        if (!file.baseFile.exists() && !File(dir, "networks.v1.bak").exists())
            return@locked Settings()
        val blob = file.readFully()
        require(blob.size >= 28)
        val dec = Cipher.getInstance("AES/GCM/NoPadding")
        dec.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, blob, 0, 12))
        dec.updateAAD(alias.toByteArray())
        Settings.decode(dec.doFinal(blob, 12, blob.size - 12).decodeToString())
    }

    fun write(settings: Settings) = locked {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(!file.baseFile.exists()))
        cipher.updateAAD(alias.toByteArray())
        require(cipher.iv.size == 12)
        val encrypted = cipher.doFinal(settings.encode().toByteArray())
        val out = file.startWrite()
        try {
            out.write(cipher.iv)
            out.write(encrypted)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }
}
