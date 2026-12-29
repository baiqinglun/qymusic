package com.qymusic.player.s3

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class S3Config(
    val endpoint: String = "",
    val region: String = "us-east-1",
    val bucket: String = "",
    val prefix: String = "qymusic",
    val accessKeyId: String = "",
    val secretAccessKey: String = "",
    val pathStyle: Boolean = true,
    val metadataSyncEnabled: Boolean = true,
    val autoUploadAudio: Boolean = false,
    /** 规格确认：另一台手机默认不同步歌曲音频，按需点播边听边下。 */
    val autoDownloadAudio: Boolean = false,
    val wifiOnlyAudioSync: Boolean = true,
) {
    val normalizedEndpoint: String
        get() = endpoint.trim().trimEnd('/')

    val normalizedRegion: String
        get() = region.trim().ifBlank { "us-east-1" }

    val normalizedBucket: String
        get() = bucket.trim().trim('/')

    val normalizedPrefix: String
        get() = prefix.trim().trim('/')

    val isConfigured: Boolean
        get() = normalizedEndpoint.isNotBlank() &&
            normalizedBucket.isNotBlank() &&
            accessKeyId.trim().isNotBlank() &&
            secretAccessKey.isNotBlank()

    val isCleartextHttp: Boolean
        get() = normalizedEndpoint.lowercase().startsWith("http://")

    fun objectKey(relativePath: String): String {
        val cleanRel = relativePath.trimStart('/')
        return if (normalizedPrefix.isBlank()) cleanRel else "$normalizedPrefix/$cleanRel"
    }

    fun validate(): String? {
        if (normalizedEndpoint.isBlank()) return "请填写 S3 Endpoint"
        val uri = runCatching { URI(normalizedEndpoint) }.getOrNull()
            ?: return "Endpoint URL 格式不正确"
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return "Endpoint 必须以 http:// 或 https:// 开头"
        if (uri.host.isNullOrBlank()) return "Endpoint 缺少主机名"
        if (normalizedBucket.isBlank()) return "请填写 Bucket 名称"
        if (accessKeyId.trim().isBlank()) return "请填写 Access Key ID"
        if (secretAccessKey.isBlank()) return "请填写 Secret Access Key"
        return null
    }
}

/** 抽象凭据加解密接口，便于 Android Keystore 运行时与 JVM 单测解耦。 */
interface S3SecretCipher {
    fun encrypt(plainText: String): String
    fun decrypt(cipherText: String): String
}

/**
 * 基于 AndroidKeyStore 的 AES/GCM/NoPadding 加密器（兼容 minSdk 24，零外部依赖）。
 * 密文格式：`v1:<base64(12-byte IV || ciphertext+16-byte GCM tag)>`
 */
class AndroidKeystoreSecretCipher(
    private val keyAlias: String = KEY_ALIAS,
) : S3SecretCipher {

    override fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        val key = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return VERSION_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    override fun decrypt(cipherText: String): String {
        if (cipherText.isEmpty()) return ""
        val payload = if (cipherText.startsWith(VERSION_PREFIX)) {
            cipherText.removePrefix(VERSION_PREFIX)
        } else {
            return ""
        }
        val combined = runCatching { Base64.decode(payload, Base64.NO_WRAP) }.getOrNull()
            ?: return ""
        if (combined.size <= GCM_IV_LENGTH_BYTES) return ""
        val iv = combined.copyOfRange(0, GCM_IV_LENGTH_BYTES)
        val encrypted = combined.copyOfRange(GCM_IV_LENGTH_BYTES, combined.size)
        val key = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val plainBytes = cipher.doFinal(encrypted)
        return String(plainBytes, StandardCharsets.UTF_8)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "qy_music_s3_aes_gcm_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val VERSION_PREFIX = "v1:"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
    }
}

/** 轻量键值存储抽象：Android 侧封装 SharedPreferences，JVM 单测可直接用内存 Map 验证无明文。 */
interface KeyValueBacking {
    fun getString(key: String, default: String = ""): String
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putString(key: String, value: String)
    fun putBoolean(key: String, value: Boolean)
    fun remove(key: String)
}

class SharedPrefsBacking(private val prefs: SharedPreferences) : KeyValueBacking {
    override fun getString(key: String, default: String): String =
        prefs.getString(key, default) ?: default

    override fun getBoolean(key: String, default: Boolean): Boolean =
        prefs.getBoolean(key, default)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

/**
 * S3 配置仓库：
 * - 普通配置落盘于 `qy_music_s3_config`；
 * - 凭据（secretAccessKey 与 accessKeyId）经 Android Keystore AES/GCM 加密后落盘于独立的
 *   `qy_music_s3_secret`（已在 backup_rules.xml 与 data_extraction_rules.xml 中显式排除备份）。
 */
class S3ConfigStore internal constructor(
    private val configStore: KeyValueBacking,
    private val secretStore: KeyValueBacking,
    private val cipher: S3SecretCipher,
) {
    constructor(context: Context) : this(
        configStore = SharedPrefsBacking(
            context.applicationContext.getSharedPreferences(CONFIG_PREFS_NAME, Context.MODE_PRIVATE),
        ),
        secretStore = SharedPrefsBacking(
            context.applicationContext.getSharedPreferences(SECRET_PREFS_NAME, Context.MODE_PRIVATE),
        ),
        cipher = AndroidKeystoreSecretCipher(),
    )

    private val _config = MutableStateFlow(load())
    val config: StateFlow<S3Config> = _config.asStateFlow()

    fun load(): S3Config {
        val encryptedSecret = secretStore.getString(KEY_SECRET_ACCESS_KEY_ENC, "")
        val encryptedAccess = secretStore.getString(KEY_ACCESS_KEY_ID_ENC, "")
        val secretKey = if (encryptedSecret.isNotBlank()) {
            runCatching { cipher.decrypt(encryptedSecret) }.getOrDefault("")
        } else {
            ""
        }
        val accessKey = if (encryptedAccess.isNotBlank()) {
            runCatching { cipher.decrypt(encryptedAccess) }.getOrDefault("")
        } else {
            ""
        }
        return S3Config(
            endpoint = configStore.getString(KEY_ENDPOINT, ""),
            region = configStore.getString(KEY_REGION, "us-east-1"),
            bucket = configStore.getString(KEY_BUCKET, ""),
            prefix = configStore.getString(KEY_PREFIX, "qymusic"),
            accessKeyId = accessKey,
            secretAccessKey = secretKey,
            pathStyle = configStore.getBoolean(KEY_PATH_STYLE, true),
            metadataSyncEnabled = configStore.getBoolean(KEY_METADATA_SYNC, true),
            autoUploadAudio = configStore.getBoolean(KEY_AUTO_UPLOAD_AUDIO, false),
            autoDownloadAudio = configStore.getBoolean(KEY_AUTO_DOWNLOAD_AUDIO, false),
            wifiOnlyAudioSync = configStore.getBoolean(KEY_WIFI_ONLY_AUDIO, true),
        )
    }

    fun save(updated: S3Config) {
        configStore.putString(KEY_ENDPOINT, updated.endpoint.trim())
        configStore.putString(KEY_REGION, updated.normalizedRegion)
        configStore.putString(KEY_BUCKET, updated.bucket.trim())
        configStore.putString(KEY_PREFIX, updated.prefix.trim())
        configStore.putBoolean(KEY_PATH_STYLE, updated.pathStyle)
        configStore.putBoolean(KEY_METADATA_SYNC, updated.metadataSyncEnabled)
        configStore.putBoolean(KEY_AUTO_UPLOAD_AUDIO, updated.autoUploadAudio)
        configStore.putBoolean(KEY_AUTO_DOWNLOAD_AUDIO, updated.autoDownloadAudio)
        configStore.putBoolean(KEY_WIFI_ONLY_AUDIO, updated.wifiOnlyAudioSync)

        if (updated.accessKeyId.isBlank()) {
            secretStore.remove(KEY_ACCESS_KEY_ID_ENC)
        } else {
            secretStore.putString(KEY_ACCESS_KEY_ID_ENC, cipher.encrypt(updated.accessKeyId.trim()))
        }
        if (updated.secretAccessKey.isBlank()) {
            secretStore.remove(KEY_SECRET_ACCESS_KEY_ENC)
        } else {
            secretStore.putString(KEY_SECRET_ACCESS_KEY_ENC, cipher.encrypt(updated.secretAccessKey))
        }
        _config.value = updated
    }

    companion object {
        const val CONFIG_PREFS_NAME = "qy_music_s3_config"
        const val SECRET_PREFS_NAME = "qy_music_s3_secret"

        private const val KEY_ENDPOINT = "endpoint"
        private const val KEY_REGION = "region"
        private const val KEY_BUCKET = "bucket"
        private const val KEY_PREFIX = "prefix"
        private const val KEY_PATH_STYLE = "path_style"
        private const val KEY_METADATA_SYNC = "metadata_sync_enabled"
        private const val KEY_AUTO_UPLOAD_AUDIO = "auto_upload_audio"
        private const val KEY_AUTO_DOWNLOAD_AUDIO = "auto_download_audio"
        private const val KEY_WIFI_ONLY_AUDIO = "wifi_only_audio_sync"
        internal const val KEY_ACCESS_KEY_ID_ENC = "access_key_id_enc"
        internal const val KEY_SECRET_ACCESS_KEY_ENC = "secret_access_key_enc"
    }
}
