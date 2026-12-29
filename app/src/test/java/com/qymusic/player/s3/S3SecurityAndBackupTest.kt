package com.qymusic.player.s3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64

class S3SecurityAndBackupTest {

    private class InMemoryBacking : KeyValueBacking {
        val strings = linkedMapOf<String, String>()
        val booleans = linkedMapOf<String, Boolean>()

        override fun getString(key: String, default: String): String = strings[key] ?: default
        override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default
        override fun putString(key: String, value: String) { strings[key] = value }
        override fun putBoolean(key: String, value: Boolean) { booleans[key] = value }
        override fun remove(key: String) {
            strings.remove(key)
            booleans.remove(key)
        }
    }

    private class ReversibleTestCipher : S3SecretCipher {
        override fun encrypt(plainText: String): String {
            val xor = plainText.toByteArray(StandardCharsets.UTF_8).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            return "enc:" + Base64.getEncoder().encodeToString(xor)
        }

        override fun decrypt(cipherText: String): String {
            val raw = Base64.getDecoder().decode(cipherText.removePrefix("enc:"))
            val plain = raw.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            return String(plain, StandardCharsets.UTF_8)
        }
    }

    @Test
    fun `S3ConfigStore encrypts credentials and never persists plaintext secretAccessKey`() {
        val configBacking = InMemoryBacking()
        val secretBacking = InMemoryBacking()
        val store = S3ConfigStore(configBacking, secretBacking, ReversibleTestCipher())

        val secret = "wJalrXUtnFEMI/K7MDENG/bPxRfiCY-SuperSecret"
        val access = "AKIAIOSFODNN7EXAMPLE"
        val input = S3Config(
            endpoint = "https://s3.example.com",
            region = "ap-east-1",
            bucket = "qymusic-sync",
            prefix = "personal",
            accessKeyId = access,
            secretAccessKey = secret,
            pathStyle = true,
            autoDownloadAudio = false,
            wifiOnlyAudioSync = true,
        )
        store.save(input)

        // 配置与密钥文件中绝不能出现任何明文 SecretAccessKey 或 AccessKeyId
        assertFalse(configBacking.strings.values.any { it.contains(secret) || it.contains(access) })
        assertFalse(secretBacking.strings.values.any { it.contains(secret) || it.contains(access) })
        assertTrue(secretBacking.strings[S3ConfigStore.KEY_SECRET_ACCESS_KEY_ENC]!!.startsWith("enc:"))

        // 回读后应精确还原，且 autoDownloadAudio 默认保持 false
        val loaded = store.load()
        assertEquals(secret, loaded.secretAccessKey)
        assertEquals(access, loaded.accessKeyId)
        assertFalse(loaded.autoDownloadAudio)
        assertTrue(loaded.wifiOnlyAudioSync)
    }

    @Test
    fun `backup_rules and data_extraction_rules explicitly exclude S3 secret preferences`() {
        val projectRoot = findAppModuleDir()
        val backupRules = File(projectRoot, "src/main/res/xml/backup_rules.xml").readText()
        val extractionRules = File(projectRoot, "src/main/res/xml/data_extraction_rules.xml").readText()

        val expectedSecretXml = "${S3ConfigStore.SECRET_PREFS_NAME}.xml"
        assertTrue(
            "backup_rules.xml must exclude $expectedSecretXml",
            backupRules.contains("exclude") && backupRules.contains(expectedSecretXml),
        )
        assertTrue(
            "data_extraction_rules.xml must exclude $expectedSecretXml in cloud-backup and device-transfer",
            extractionRules.contains("<cloud-backup>") &&
                extractionRules.contains("<device-transfer>") &&
                extractionRules.split(expectedSecretXml).size >= 3,
        )
    }

    private fun findAppModuleDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return when {
            File(cwd, "src/main/res/xml/backup_rules.xml").exists() -> cwd
            File(cwd, "app/src/main/res/xml/backup_rules.xml").exists() -> File(cwd, "app")
            else -> error("Unable to locate app module directory from ${cwd.absolutePath}")
        }
    }
}
