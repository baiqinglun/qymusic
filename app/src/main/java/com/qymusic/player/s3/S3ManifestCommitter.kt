package com.qymusic.player.s3

import java.io.IOException
import java.util.UUID

/**
 * 一次条件提交需要准备的远端分片与清单构建结果。
 */
data class ManifestCommitProposal(
    val manifest: S3Manifest,
    /** 需要先于 manifest.json 写入的分片（objectKey -> bytes）。 */
    val shardPayloads: Map<String, ByteArray>,
)

data class ManifestCommitResult(
    val manifest: S3Manifest,
    val etag: String?,
    val attempts: Int,
    val recoveredFromLostResponse: Boolean = false,
)

class ManifestConflictException(message: String) : IOException(message)

/**
 * S3 条件写并发防覆盖提交器（对应规格第 3 节）：
 * 1. 先写入所有变更的分片 JSON，最后用 `If-Match: <lastEtag>`（首次 `If-None-Match: *`）条件 `PUT meta/manifest.json`；
 * 2. 遇 `412 Precondition Failed` 重新 `GET manifest.json` 并回调重新合并，再重试（默认最多 3 次）；
 * 3. 若 `PUT manifest.json` 超时/断连（响应丢失）但服务端已实际落盘，重试前先 `GET manifest.json` 校验
 *    `commitId` 或各分片 SHA-256；若一致则视为成功（幂等恢复，不误报、不丢失合并项）。
 */
class S3ManifestCommitter(
    private val client: S3Client,
    private val manifestKey: String,
    private val maxAttempts: Int = 3,
    private val commitIdGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    /**
     * @param buildProposal 传入当前远端最新 `(remoteManifest, remoteEtag, commitId)`，返回合并后的分片与新清单。
     */
    suspend fun commitWithRetry(
        initialRemoteManifest: S3Manifest?,
        initialRemoteEtag: String?,
        buildProposal: suspend (
            remoteManifest: S3Manifest?,
            remoteEtag: String?,
            commitId: String,
        ) -> ManifestCommitProposal,
    ): ManifestCommitResult {
        var currentManifest = initialRemoteManifest
        var currentEtag = initialRemoteEtag

        for (attempt in 1..maxAttempts) {
            val commitId = commitIdGenerator()
            val proposal = buildProposal(currentManifest, currentEtag, commitId)

            // 1. 先写分片对象，再原子提交 manifest.json
            for ((objectKey, bytes) in proposal.shardPayloads) {
                val shardResult = client.putObjectBytes(
                    objectKey = objectKey,
                    bytes = bytes,
                    contentType = "application/json; charset=utf-8",
                )
                if (!shardResult.isSuccess) {
                    throw S3HttpException(shardResult.statusCode, shardResult.responseBody)
                }
            }

            // 2. 条件 PUT meta/manifest.json
            val manifestBytes = proposal.manifest.toJsonBytes()
            val ifMatch = currentEtag?.takeIf { it.isNotBlank() }
            val ifNoneMatch = if (ifMatch == null) "*" else null

            val putResult = try {
                client.putObjectBytes(
                    objectKey = manifestKey,
                    bytes = manifestBytes,
                    contentType = "application/json; charset=utf-8",
                    ifMatch = ifMatch,
                    ifNoneMatch = ifNoneMatch,
                )
            } catch (ioError: IOException) {
                // 3. 响应丢失幂等保护：回查服务端最新 manifest
                val fetched = runCatching { fetchRemoteManifest() }.getOrNull()
                if (fetched != null && isSameCommit(fetched.first, proposal.manifest)) {
                    return ManifestCommitResult(
                        manifest = fetched.first,
                        etag = fetched.second,
                        attempts = attempt,
                        recoveredFromLostResponse = true,
                    )
                }
                if (attempt == maxAttempts) throw ioError
                if (fetched != null) {
                    currentManifest = fetched.first
                    currentEtag = fetched.second
                }
                continue
            }

            if (putResult.isSuccess) {
                return ManifestCommitResult(
                    manifest = proposal.manifest,
                    etag = putResult.etag,
                    attempts = attempt,
                )
            }

            if (putResult.isPreconditionFailed) {
                // 412 冲突：先拉取最新 manifest，检查是否其实是刚才的提交已生效，否则重合并重试
                val fetched = fetchRemoteManifest()
                if (fetched != null && isSameCommit(fetched.first, proposal.manifest)) {
                    return ManifestCommitResult(
                        manifest = fetched.first,
                        etag = fetched.second,
                        attempts = attempt,
                        recoveredFromLostResponse = true,
                    )
                }
                if (attempt == maxAttempts) {
                    throw ManifestConflictException(
                        "manifest.json 条件提交连续 $maxAttempts 次冲突 (HTTP 412)，请稍后重试",
                    )
                }
                currentManifest = fetched?.first
                currentEtag = fetched?.second
                continue
            }

            throw S3HttpException(putResult.statusCode, putResult.responseBody)
        }

        throw ManifestConflictException("manifest.json 条件提交超过最大重试次数 ($maxAttempts)")
    }

    suspend fun fetchRemoteManifest(): Pair<S3Manifest, String?>? {
        val res = client.getObjectBytes(manifestKey) ?: return null
        val manifest = S3Manifest.fromJsonBytes(res.bytes)
        return manifest to res.etag
    }

    companion object {
        internal fun isSameCommit(remote: S3Manifest, local: S3Manifest): Boolean {
            if (remote.commitId.isNotBlank() && remote.commitId == local.commitId) return true
            if (remote.updatedBy == local.updatedBy &&
                remote.shards.size == local.shards.size &&
                remote.shards.all { (k, v) -> local.shards[k]?.sha256 == v.sha256 } &&
                remote.statDevices.toSet() == local.statDevices.toSet() &&
                remote.historyDevices.toSet() == local.historyDevices.toSet()
            ) {
                return true
            }
            return false
        }
    }
}
