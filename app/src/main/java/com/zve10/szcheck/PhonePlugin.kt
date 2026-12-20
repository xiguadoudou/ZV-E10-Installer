package com.zve10.szcheck

import android.content.Context
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val PREFIX = "手机插件缓存 · "
private const val INCOMPLETE = "${PREFIX}未完成 · "
private val cacheLock = Mutex()

internal fun isPluginRetryable(summary: String): Boolean = summary.startsWith(INCOMPLETE)

internal suspend fun downloadPhonePlugin(
    app: Context,
    mode: DownloadMode = DownloadMode.AUTO,
    customMirror: String = "",
    manifest: InstallManifest = InstallManifest.DEFAULT,
    edition: PluginEdition = PluginEdition.FULL,
    report: (String) -> Unit
): PluginDownload =
    withContext(Dispatchers.IO) {
        cacheLock.withLock {
            if (edition == PluginEdition.CUSTOM) {
                report(PREFIX + "正在核对已导入的本地自定义插件（ABI 与 SHA-256）")
                return@withLock CustomPluginStore.loadVerified(app)
            }
            val directory = runCatching { app.noBackupFilesDir }.getOrNull()
                ?: throw LinkError("无法访问手机应用存储")
            val mirrors = MirrorPolicy.buildList(mode, customMirror)
            val client = PluginClient(
                cache = PluginCache(File(directory, "plugins"), edition.cacheFile),
                mirrors = mirrors,
                mirrorFirst = mode == DownloadMode.MIRROR_FIRST,
                enforceCompatibility = true,
                manifest = manifest,
                edition = edition
            )
            suspendCancellableCoroutine { pending ->
                pending.invokeOnCancellation { client.cancel() }
                pending.resumeWith(runCatching {
                    pending.context.ensureActive()
                    var step = PluginStep.VERSION
                    val file = try {
                        client.latest { transfer ->
                            pending.context.ensureActive()
                            step = transfer.step
                            if (transfer.announce) report(PREFIX + transfer.message)
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: ReleaseProblem) {
                        throw LinkError("插件${step.title}失败", "${failure.message} · ${client.cacheNotice()}")
                    } catch (_: Exception) {
                        throw LinkError("插件${step.title}失败", "请检查网络和应用存储 · ${client.cacheNotice()}")
                    }
                    pending.context.ensureActive()
                    VersionCatalog.rememberVerified(app, file.release)
                    file
                })
            }
        }
    }

/** Each invocation gets fresh release metadata. Only a summary leaves this boundary. */
internal suspend fun preparePhonePlugin(app: Context, report: (String) -> Unit): String =
    withContext(Dispatchers.IO) {
        cacheLock.withLock {
            val directory = runCatching { app.noBackupFilesDir }.getOrNull()
                ?: return@withLock INCOMPLETE + "无法访问手机应用存储"
            PluginClient(PluginCache(File(directory, "plugins"))).phoneStatus(report)
        }
    }

/** Already on an IO worker. Disconnect the active HTTPS request on cancellation,
 * including when a blocking read is waiting for the next response chunk. */
internal suspend fun PluginClient.phoneStatus(report: (String) -> Unit): String =
    suspendCancellableCoroutine { pending ->
        pending.invokeOnCancellation { cancel() }
        pending.resumeWith(runCatching {
            pending.context.ensureActive()
            var step = PluginStep.VERSION
            val file = try {
                latest { transfer ->
                    pending.context.ensureActive()
                    step = transfer.step
                    if (transfer.announce) report(PREFIX + transfer.message)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: ReleaseProblem) {
                return@runCatching INCOMPLETE + "${step.title}失败 · ${failure.message} · ${cacheNotice()}"
            } catch (_: Exception) {
                return@runCatching INCOMPLETE + "${step.title}失败，请检查网络和应用存储 · ${cacheNotice()}"
            }
            pending.context.ensureActive()
            if (file.cacheSaved) PREFIX + "${file.release.label} · ${file.source.label} · 校验通过"
            else INCOMPLETE + "${file.release.label} 校验通过，保存失败，请检查剩余空间 · ${cacheNotice()}"
        })
    }
