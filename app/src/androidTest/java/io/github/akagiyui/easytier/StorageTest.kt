package io.github.akagiyui.easytier

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.akagiyui.easytier.model.*
import io.github.akagiyui.easytier.ui.MeshQr
import java.io.File
import java.security.GeneralSecurityException
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageTest {
    @Test
    fun encryptedProfilesFailClosedOnDamage() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "vault-" + UUID.randomUUID()).apply { mkdirs() }
        try {
            val privateContext =
                object : ContextWrapper(base) {
                    override fun getNoBackupFilesDir() = root
                }
            val vault = Vault(privateContext)
            val seed = Network.fresh("Android", emptyList())
            val data = Settings(networks = listOf(seed))
            vault.write(data)
            assertEquals(data, vault.read())
            val disk = File(root, "networks.v1")
            val blob = disk.readBytes()
            assertFalse(blob.decodeToString().contains(seed.proxyPassword))
            blob[blob.lastIndex] = (blob.last().toInt() xor 1).toByte()
            disk.writeBytes(blob)
            assertThrows(GeneralSecurityException::class.java) { vault.read() }
            assertArrayEquals(blob, disk.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun chineseQrRoundTripAndOverflow() {
        val payload =
            "instance_name = \"工作室\"\n[network_identity]\nnetwork_name = \"Lab\"\nnetwork_secret = \"${UUID.randomUUID()}\""
        val bitmap = MeshQr.encode(payload)
        try {
            assertEquals(payload, MeshQr.decode(bitmap))
        } finally {
            bitmap.recycle()
        }
        assertThrows(IllegalArgumentException::class.java) { MeshQr.encode("网".repeat(800)) }
    }
}
