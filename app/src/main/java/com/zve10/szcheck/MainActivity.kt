package com.zve10.szcheck

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    private val model: CheckModel by viewModels()

    private val sdTreeLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data ?: return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        model.onSdTreeSelected(uri)
    }

    private val customPluginLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) model.importCustomPlugin(uri)
    }

    private val lutFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) model.importLocalSdAssets(SdAssetKind.LUT, uris)
    }

    private val poseFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) model.importLocalSdAssets(SdAssetKind.POSE, uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state by model.state.collectAsState()
            CheckScreen(
                state = state,
                onSelectMode = model::selectMode,
                onSelectPluginEdition = model::selectPluginEdition,
                onImportCustomPlugin = ::pickCustomPlugin,
                onClearCustomPlugin = model::clearCustomPlugin,
                onSelectDownloadMode = model::selectDownloadMode,
                onCustomMirrorChange = model::setCustomMirror,
                onRefreshEnv = model::refreshEnv,
                onOpenShizuku = ::openShizuku,
                onOpenUrl = ::openUrl,
                onDownloadAppUpdate = { model.startAppUpdate { path -> runOnUiThread { installApk(path) } } },
                onCancelAppUpdate = model::cancelAppUpdate,
                onInstallAppUpdate = { path -> installApk(path) },
                onInstall = { model.start(RunAction.INSTALL) },
                onInspect = { model.start(RunAction.INSPECT) },
                onRollback = {
                    model.closeSdTools()
                    model.start(RunAction.DISABLE_PRELOAD)
                },
                onRestoreWarmBoot = {
                    model.closeSdTools()
                    model.start(RunAction.RESTORE_WARMBOOT)
                },
                onDropWbiSnapshot = {
                    model.closeSdTools()
                    model.start(RunAction.DROP_WBI_SNAPSHOT)
                },
                onOpenSdTools = model::openSdTools,
                onCloseSdTools = model::closeSdTools,
                onOpenSdAssets = model::openSdAssets,
                onCloseSdAssets = model::closeSdAssets,
                onPickSdRoot = ::pickSdRoot,
                onRefreshSdFlags = model::refreshSdFlags,
                onRefreshSdAssets = model::refreshSdAssets,
                onRefreshSdCatalog = model::refreshSdCatalog,
                onInstallOnlineSdPacks = model::installOnlineSdPacks,
                onImportLocalLuts = ::pickLocalLuts,
                onImportLocalPoses = ::pickLocalPoses,
                onDeleteSdAsset = model::deleteSdAsset,
                onWriteSdOff = { model.writeSdFlag(SdCardTools.FLAG_OFF) },
                onWriteSdUninstall = { model.writeSdFlag(SdCardTools.FLAG_UNINSTALL) },
                onDeleteSdFlags = model::deleteAllSdFlags,
                onConfirmInstall = model::confirmInstall,
                onDeclineInstall = model::declineInstall,
                onConfirmManualEject = model::confirmManualEject,
                onStop = model::stop,
                onHome = model::home,
                onRestoreUsb = model::restoreUsbRules,
                onClearPending = model::clearPendingReview,
                onCopy = {
                    val report = state.reportText()
                    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                        ClipData.newPlainText("ZV-E10", report)
                    )
                    if (Build.VERSION.SDK_INT < 33) {
                        Toast.makeText(this, "日志已复制", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
    }

    private fun openShizuku() {
        runCatching {
            val intent = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
            startActivity(requireNotNull(intent))
        }.onFailure {
            Toast.makeText(this, "未找到 Shizuku，请先安装并启动。", Toast.LENGTH_LONG).show()
        }
    }

    private fun openUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(this, "无法打开浏览器，请手动访问 GitHub Releases。", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickSdRoot() {
        runCatching {
            sdTreeLauncher.launch(SdCardTools.buildOpenSdTreeIntent(this))
        }.onFailure {
            Toast.makeText(this, "无法打开系统文件选择器，请确认系统文件管理器未被禁用。", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickCustomPlugin() {
        runCatching {
            customPluginLauncher.launch(arrayOf("*/*"))
        }.onFailure {
            Toast.makeText(this, "无法打开文件选择器，请确认系统文件管理器未被禁用。", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickLocalLuts() {
        runCatching {
            lutFilesLauncher.launch(arrayOf("*/*"))
        }.onFailure {
            Toast.makeText(this, "无法打开文件选择器，请确认系统文件管理器未被禁用。", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickLocalPoses() {
        runCatching {
            poseFilesLauncher.launch(arrayOf("*/*"))
        }.onFailure {
            Toast.makeText(this, "无法打开文件选择器，请确认系统文件管理器未被禁用。", Toast.LENGTH_LONG).show()
        }
    }

    private fun installApk(apkPath: String) {
        val file = File(apkPath)
        if (!file.isFile) {
            Toast.makeText(this, "安装包缓存不存在，请重新下载。", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "请开启「允许来自此来源的应用」，开启后返回点击「立即安装」", Toast.LENGTH_LONG).show()
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                )
            }
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }.onFailure {
            Toast.makeText(this, "无法拉起系统安装器，请点「浏览器打开」手动安装。", Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        model.visibility(true)
        model.refreshEnv()
    }

    override fun onPause() {
        model.visibility(false)
        super.onPause()
    }
}

class CheckModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("installer_state", Context.MODE_PRIVATE)
    private val lock = Any()
    private val ui = MutableStateFlow(
        CheckUi(
            pluginEdition = runCatching {
                PluginEdition.valueOf(prefs.getString("plugin_edition", PluginEdition.FULL.name) ?: PluginEdition.FULL.name)
            }.getOrDefault(PluginEdition.FULL),
            customPlugin = CustomPluginStore.readMeta(app),
            downloadMode = runCatching {
                DownloadMode.valueOf(prefs.getString("download_mode", DownloadMode.AUTO.name) ?: DownloadMode.AUTO.name)
            }.getOrDefault(DownloadMode.AUTO),
            customMirror = prefs.getString("custom_mirror", "") ?: "",
            pendingReview = prefs.getBoolean("pending_review", false),
            restoreNeeded = prefs.getBoolean("restore_needed", false)
        )
    )
    val state = ui.asStateFlow()

    private var generation = 0
    private var job: Job? = null
    private var resultJob: Job? = null
    private var updateJob: Job? = null
    private var activeShizuku: InstallRun? = null
    private var activeRoot: RootRun? = null
    private var observer = ResultObserver()
    @Volatile private var inFront = false
    @Volatile private var updateChecked = false

    init {
        refreshEnv()
        checkAppUpdateOnce()
    }

    private fun checkAppUpdateOnce() {
        if (updateChecked) return
        updateChecked = true
        val mode = ui.value.downloadMode
        val custom = ui.value.customMirror
        viewModelScope.launch(Dispatchers.IO) {
            val found = PluginCompatibility.checkInstallerUpdate(
                currentVersion = BuildConfig.VERSION_NAME,
                mode = mode,
                customMirror = custom
            )
            if (found != null) {
                synchronized(lock) {
                    ui.value = ui.value.copy(appUpdate = found)
                }
            }
        }
    }

    fun startAppUpdate(onReady: (String) -> Unit) {
        val info = ui.value.appUpdate ?: return
        if (updateJob?.isActive == true) return
        val app = getApplication<Application>()
        val mode = ui.value.downloadMode
        val custom = ui.value.customMirror
        val updater = AppUpdater(File(app.cacheDir, "updates"))
        updateJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val apkFile = updater.downloadAndVerify(
                    info = info,
                    mode = mode,
                    customMirror = custom,
                    cancelled = { !isActive },
                    onProgress = { prog ->
                        synchronized(lock) {
                            ui.value = ui.value.copy(appUpdateProgress = prog)
                        }
                    }
                )
                onReady(apkFile.absolutePath)
            } catch (e: Exception) {
                if (isActive) {
                    synchronized(lock) {
                        ui.value = ui.value.copy(
                            appUpdateProgress = AppUpdateProgress(
                                stage = UpdateStage.FAILED,
                                message = e.message ?: "下载失败"
                            )
                        )
                    }
                }
            }
        }
    }

    fun cancelAppUpdate() {
        updateJob?.cancel()
        updateJob = null
        synchronized(lock) {
            ui.value = ui.value.copy(appUpdateProgress = AppUpdateProgress())
        }
    }

    fun openSdTools() {
        synchronized(lock) {
            if (ui.value.running) return
            ui.value = ui.value.copy(showSdTools = true, showSdAssets = false)
        }
        refreshSdFlags()
    }

    fun closeSdTools() {
        synchronized(lock) {
            ui.value = ui.value.copy(showSdTools = false)
        }
    }

    fun openSdAssets() {
        val app = getApplication<Application>()
        synchronized(lock) {
            if (ui.value.running) return
            val cur = ui.value.sdAssets
            val initCatalog = if (cur.catalog.catalogVersion.isBlank()) {
                SdAssetManager.loadBuiltInCatalog(app)
            } else cur.catalog
            ui.value = ui.value.copy(
                showSdAssets = true,
                showSdTools = false,
                sdAssets = cur.copy(catalog = initCatalog)
            )
        }
        refreshSdAssets()
        refreshSdCatalog()
    }

    fun closeSdAssets() {
        synchronized(lock) {
            ui.value = ui.value.copy(showSdAssets = false)
        }
    }

    fun refreshSdCatalog() {
        if (ui.value.sdAssets.catalogLoading) return
        val app = getApplication<Application>()
        val dlMode = ui.value.downloadMode
        val customMirror = ui.value.customMirror
        synchronized(lock) {
            ui.value = ui.value.copy(sdAssets = ui.value.sdAssets.copy(catalogLoading = true))
        }
        viewModelScope.launch(Dispatchers.IO) {
            val latest = runCatching {
                SdAssetManager.fetchLatestCatalog(app, dlMode, customMirror)
            }.getOrElse { SdAssetManager.loadBuiltInCatalog(app) }
            synchronized(lock) {
                ui.value = ui.value.copy(
                    sdAssets = ui.value.sdAssets.copy(
                        catalog = latest,
                        catalogLoading = false
                    )
                )
            }
        }
    }

    fun onSdTreeSelected(uri: Uri) {
        val app = getApplication<Application>()
        val catalog = ui.value.sdAssets.catalog
        viewModelScope.launch(Dispatchers.IO) {
            val flagStatus = runCatching {
                SdCardTools.inspectRoot(app, uri, statusMessage = "已连接 SD 卡根目录，请选择下方操作。")
            }.getOrElse { e ->
                SdFlagStatus(treeUri = uri, statusMessage = "无法读取所选目录：${e.message ?: "权限失效"}", isError = true)
            }
            val assetStatus = runCatching {
                SdAssetManager.inspectSdAssets(app, uri, catalog, statusMessage = "已连接相机 SD 卡，可以写入滤镜包与姿势线稿。")
            }.getOrElse { e ->
                SdAssetsState(treeUri = uri, catalog = catalog, statusMessage = "无法读取 SD 卡素材目录：${e.message ?: "权限失效"}", isError = true)
            }
            synchronized(lock) {
                ui.value = ui.value.copy(
                    sdFlags = flagStatus,
                    sdAssets = assetStatus.copy(
                        catalog = ui.value.sdAssets.catalog,
                        catalogLoading = ui.value.sdAssets.catalogLoading
                    )
                )
            }
        }
    }

    fun refreshSdAssets() {
        val uri = ui.value.sdAssets.treeUri ?: ui.value.sdFlags.treeUri ?: return
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val curCatalog = ui.value.sdAssets.catalog
            val status = runCatching {
                SdAssetManager.inspectSdAssets(app, uri, curCatalog)
            }.getOrElse {
                SdAssetsState(catalog = curCatalog, statusMessage = "原 SD 卡目录授权已失效或已拔出，请重新选择相机 SD 卡根目录。", isError = true)
            }
            synchronized(lock) {
                ui.value = ui.value.copy(
                    sdAssets = status.copy(
                        catalog = ui.value.sdAssets.catalog,
                        catalogLoading = ui.value.sdAssets.catalogLoading
                    )
                )
            }
        }
    }

    fun installOnlineSdPacks(packs: List<OnlineSdPack>) {
        if (packs.isEmpty()) return
        val uri = ui.value.sdAssets.treeUri ?: ui.value.sdFlags.treeUri ?: return
        if (ui.value.sdAssets.busy) return
        val app = getApplication<Application>()
        val dlMode = ui.value.downloadMode
        val customMirror = ui.value.customMirror
        viewModelScope.launch(Dispatchers.IO) {
            synchronized(lock) {
                ui.value = ui.value.copy(
                    sdAssets = ui.value.sdAssets.copy(
                        busy = true,
                        progressText = "准备下载 ${packs.size} 个素材包…",
                        statusMessage = "",
                        isError = false
                    )
                )
            }
            val succeeded = mutableListOf<String>()
            val failed = mutableListOf<String>()
            for ((idx, pack) in packs.withIndex()) {
                synchronized(lock) {
                    ui.value = ui.value.copy(
                        sdAssets = ui.value.sdAssets.copy(
                            busy = true,
                            progressText = "正在下载并写入 (${idx + 1}/${packs.size})：${pack.title}…"
                        )
                    )
                }
                try {
                    val (bytes, via) = SdAssetManager.downloadPack(pack, dlMode, customMirror)
                    val savedName = SdAssetManager.writeAssetToSd(app, uri, pack.kind, pack.fileName, bytes)
                    succeeded.add("$savedName（$via）")
                } catch (e: Exception) {
                    failed.add("${pack.title}：${e.message ?: "失败"}")
                }
            }
            val curCatalog = ui.value.sdAssets.catalog
            val refreshedBase = runCatching {
                SdAssetManager.inspectSdAssets(app, uri, curCatalog)
            }.getOrNull()
            val bundleCount = refreshedBase?.installedPoses?.count { it.name.lowercase().endsWith(".zppose") } ?: 0
            val msg = buildString {
                if (succeeded.isNotEmpty()) append("写入成功（${succeeded.size}/${packs.size}）：${succeeded.joinToString("、")}。")
                if (packs.any { it.kind == SdAssetKind.POSE } && bundleCount > SdAssetManager.MAX_CAMERA_POSE_BUNDLES) {
                    append("\n⚠️ 当前 /ZVP/POSES/ 已有 $bundleCount 个 .zppose 包，相机最多识别 ${SdAssetManager.MAX_CAMERA_POSE_BUNDLES} 个，请删除多余包。")
                }
                if (failed.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    append("写入失败：${failed.joinToString("；")}")
                }
                if (succeeded.isNotEmpty()) append("\n完成后请先在手机安全弹出 SD 卡再拔线。")
            }
            val refreshed = refreshedBase?.copy(
                statusMessage = msg,
                isError = succeeded.isEmpty() && failed.isNotEmpty()
            ) ?: ui.value.sdAssets.copy(busy = false, progressText = "", statusMessage = msg, isError = true)
            synchronized(lock) {
                ui.value = ui.value.copy(
                    sdAssets = refreshed.copy(
                        catalog = ui.value.sdAssets.catalog,
                        catalogLoading = ui.value.sdAssets.catalogLoading
                    )
                )
            }
        }
    }

    fun importLocalSdAssets(kind: SdAssetKind, uris: List<Uri>) {
        val treeUri = ui.value.sdAssets.treeUri ?: ui.value.sdFlags.treeUri ?: return
        if (ui.value.sdAssets.busy) return
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            synchronized(lock) {
                ui.value = ui.value.copy(
                    sdAssets = ui.value.sdAssets.copy(
                        busy = true,
                        progressText = "正在校验并写入 ${uris.size} 个本地${kind.label}…"
                    )
                )
            }
            val curCatalog = ui.value.sdAssets.catalog
            val status = runCatching {
                SdAssetManager.importLocalUrisToSd(app, treeUri, kind, uris, curCatalog)
            }.getOrElse { e ->
                ui.value.sdAssets.copy(busy = false, progressText = "", statusMessage = e.message ?: "导入失败", isError = true)
            }
            synchronized(lock) {
                ui.value = ui.value.copy(
                    sdAssets = status.copy(
                        catalog = ui.value.sdAssets.catalog,
                        catalogLoading = ui.value.sdAssets.catalogLoading
                    )
                )
            }
        }
    }

    fun deleteSdAsset(item: SdStoredItem) {
        val treeUri = ui.value.sdAssets.treeUri ?: ui.value.sdFlags.treeUri ?: return
        if (ui.value.sdAssets.busy) return
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val curCatalog = ui.value.sdAssets.catalog
            val status = runCatching {
                SdAssetManager.deleteStoredItem(app, treeUri, item, curCatalog)
            }.getOrElse { e ->
                ui.value.sdAssets.copy(busy = false, statusMessage = e.message ?: "删除失败", isError = true)
            }
            synchronized(lock) {
                ui.value = ui.value.copy(
                    sdAssets = status.copy(
                        catalog = ui.value.sdAssets.catalog,
                        catalogLoading = ui.value.sdAssets.catalogLoading
                    )
                )
            }
        }
    }

    fun refreshSdFlags() {
        val uri = ui.value.sdFlags.treeUri ?: return
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val status = runCatching {
                SdCardTools.inspectRoot(app, uri)
            }.getOrElse {
                SdFlagStatus(statusMessage = "原 SD 卡目录授权已失效或已拔出，请重新选择相机 SD 卡根目录。", isError = true)
            }
            synchronized(lock) {
                ui.value = ui.value.copy(sdFlags = status)
            }
        }
    }

    fun writeSdFlag(flagBaseName: String) {
        val uri = ui.value.sdFlags.treeUri ?: return
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val status = runCatching {
                SdCardTools.writeFlag(app, uri, flagBaseName)
            }.getOrElse { e ->
                runCatching {
                    SdCardTools.inspectRoot(app, uri, statusMessage = e.message ?: "写入失败", isError = true)
                }.getOrElse {
                    SdFlagStatus(statusMessage = e.message ?: "写入失败，请重新选择 SD 卡根目录。", isError = true)
                }
            }
            synchronized(lock) {
                ui.value = ui.value.copy(sdFlags = status)
            }
        }
    }

    fun deleteAllSdFlags() {
        val uri = ui.value.sdFlags.treeUri ?: return
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val status = runCatching {
                SdCardTools.deleteAllFlags(app, uri)
            }.getOrElse { e ->
                runCatching {
                    SdCardTools.inspectRoot(app, uri, statusMessage = e.message ?: "删除失败", isError = true)
                }.getOrElse {
                    SdFlagStatus(statusMessage = e.message ?: "删除失败，请重新选择 SD 卡根目录。", isError = true)
                }
            }
            synchronized(lock) {
                ui.value = ui.value.copy(sdFlags = status)
            }
        }
    }

    fun visibility(visible: Boolean) {
        synchronized(lock) {
            inFront = visible
            if (visible) observeResult(generation) else {
                resultJob?.cancel()
                resultJob = null
            }
        }
    }

    fun selectMode(mode: InstallMode) {
        synchronized(lock) {
            if (ui.value.running) return
            ui.value = ui.value.copy(mode = mode)
        }
    }

    fun selectPluginEdition(edition: PluginEdition) {
        prefs.edit().putString("plugin_edition", edition.name).apply()
        synchronized(lock) {
            if (ui.value.running) return
            ui.value = ui.value.copy(pluginEdition = edition, customPluginError = null)
        }
    }

    fun importCustomPlugin(uri: Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val meta = CustomPluginStore.importFromUri(app, uri)
                prefs.edit().putString("plugin_edition", PluginEdition.CUSTOM.name).apply()
                synchronized(lock) {
                    ui.value = ui.value.copy(
                        pluginEdition = PluginEdition.CUSTOM,
                        customPlugin = meta,
                        customPluginError = null
                    )
                }
            } catch (e: Exception) {
                synchronized(lock) {
                    ui.value = ui.value.copy(
                        customPluginError = e.message ?: "导入失败，请确认文件是有效的 ZVE10-Plugin .so 或 .zip"
                    )
                }
            }
        }
    }

    fun clearCustomPlugin() {
        val app = getApplication<Application>()
        CustomPluginStore.clear(app)
        synchronized(lock) {
            if (ui.value.running) return
            ui.value = ui.value.copy(customPlugin = null, customPluginError = null)
        }
    }

    fun selectDownloadMode(mode: DownloadMode) {
        prefs.edit().putString("download_mode", mode.name).apply()
        synchronized(lock) {
            if (ui.value.running) return
            ui.value = ui.value.copy(downloadMode = mode)
        }
    }

    fun setCustomMirror(raw: String) {
        prefs.edit().putString("custom_mirror", raw.trim()).apply()
        synchronized(lock) {
            if (ui.value.running) return
            ui.value = ui.value.copy(customMirror = raw.trim())
        }
    }

    fun refreshEnv() {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val shizuku = probeShizuku(app)
            val su = RootShell.isSuPresent()
            val arm64 = "arm64-v8a" in Build.SUPPORTED_ABIS
            val usbHost = app.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
            val camPid = runCatching {
                val mgr = app.getSystemService(UsbManager::class.java)
                mgr?.deviceList?.values?.singleOrNull { it.vendorId == SONY && it.productId in setOf(MSC, SERVICE) }?.productId
            }.getOrNull()
            val env = EnvStatus(shizuku, su, arm64, usbHost, camPid)
            synchronized(lock) {
                ui.value = ui.value.copy(env = env)
            }
        }
    }

    private fun probeShizuku(app: Application): ShizukuState {
        return try {
            val installed = runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    app.packageManager.getPackageInfo("moe.shizuku.privileged.api", PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    app.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
                }
                true
            }.getOrDefault(false)
            if (!installed) return ShizukuState.NOT_INSTALLED
            if (!Shizuku.pingBinder()) return ShizukuState.NOT_RUNNING
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                return ShizukuState.NEEDS_PERMISSION
            }
            if (Shizuku.getUid() == 0) ShizukuState.READY_ROOT else ShizukuState.READY_ADB
        } catch (_: Throwable) {
            ShizukuState.NOT_RUNNING
        }
    }

    private fun observeResult(id: Int) {
        if (!inFront || ui.value.storageLine == null || ui.value.running || resultJob != null) return
        val app = getApplication<Application>()
        resultJob = viewModelScope.launch(Dispatchers.IO) {
            var ticks = 0
            while (true) {
                val usb = observeUsb(app)
                val text = storageAdvice(runCatching { volumes(app) }.getOrNull())
                synchronized(lock) {
                    if (id != generation || !inFront || ui.value.running || !isActive) return@launch
                    ui.value = observer.sample(ui.value, usb, text)
                }
                delay(if (ticks++ < 15) 600L else 2500L)
            }
        }
    }

    private fun saveFlags(uncertain: Boolean, restoreNeeded: Boolean, inspectOnly: Boolean) {
        val edit = prefs.edit().putBoolean("restore_needed", restoreNeeded)
        if (!inspectOnly) {
            edit.putBoolean("pending_review", uncertain)
        }
        edit.apply()
        synchronized(lock) {
            ui.value = ui.value.copy(
                restoreNeeded = restoreNeeded,
                pendingReview = if (inspectOnly) ui.value.pendingReview else uncertain
            )
        }
    }

    fun clearPendingReview() {
        prefs.edit().putBoolean("pending_review", false).apply()
        synchronized(lock) {
            if (!ui.value.running) {
                ui.value = ui.value.copy(pendingReview = false, uncertain = false)
            }
        }
    }

    fun restoreUsbRules() {
        synchronized(lock) {
            if (ui.value.running || job?.isCompleted == false) return
            val id = ++generation
            resultJob?.cancel()
            resultJob = null
            val app = getApplication<Application>()
            val prefix = "ZV-E10 插件安装器 ${BuildConfig.VERSION_NAME} · 恢复手机 USB 设置"
            ui.value = CheckUi(
                mode = InstallMode.ROOT,
                install = true,
                env = ui.value.env,
                pendingReview = ui.value.pendingReview,
                restoreNeeded = ui.value.restoreNeeded,
                phase = Phase.ROOT_PREPARE,
                title = "正在核对并恢复手机 USB 设置",
                detail = "请允许 Root 授权并等待完成。",
                logs = listOf(prefix)
            )
            job = viewModelScope.launch(Dispatchers.IO) {
                val logs = mutableListOf(prefix)
                fun append(line: String) {
                    logs.add(line)
                    synchronized(lock) {
                        if (id == generation) ui.value = ui.value.copy(logs = logs.toList())
                    }
                }
                try {
                    val ok = RootRuntimeManager(app).restoreUsbRules(::append)
                    if (ok) {
                        prefs.edit().putBoolean("restore_needed", false).apply()
                        synchronized(lock) {
                            if (id == generation) {
                                ui.value = ui.value.copy(
                                    phase = Phase.PASSED,
                                    restoreNeeded = false,
                                    title = "手机 USB 设置已恢复",
                                    detail = "已核对并恢复原有的 usb_storage 忽略规则。",
                                    advice = null
                                )
                            }
                        }
                    } else {
                        val adv = FailureGuide.build(InstallMode.ROOT, Phase.ROOT_PREPARE, "恢复未完成", "", false, true, true)
                        synchronized(lock) {
                            if (id == generation) {
                                ui.value = ui.value.copy(
                                    phase = Phase.STOPPED,
                                    title = "未能确认 USB 设置已恢复",
                                    detail = "请复制日志并重启手机。",
                                    advice = adv
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    val msg = e.message ?: e.javaClass.simpleName
                    append("❌ $msg")
                    val adv = FailureGuide.build(InstallMode.ROOT, Phase.ROOT_AUTH, msg, "", false, false, true)
                    synchronized(lock) {
                        if (id == generation) {
                            ui.value = ui.value.copy(
                                phase = Phase.STOPPED,
                                title = "恢复失败",
                                detail = msg,
                                advice = adv
                            )
                        }
                    }
                }
            }
        }
    }

    fun home() {
        synchronized(lock) {
            if (ui.value.running) return
            generation++
            resultJob?.cancel()
            resultJob = null
            ui.value = CheckUi(
                mode = ui.value.mode,
                pluginEdition = ui.value.pluginEdition,
                customPlugin = ui.value.customPlugin,
                downloadMode = ui.value.downloadMode,
                customMirror = ui.value.customMirror,
                env = ui.value.env,
                appUpdate = ui.value.appUpdate,
                appUpdateProgress = ui.value.appUpdateProgress,
                sdFlags = ui.value.sdFlags,
                sdAssets = ui.value.sdAssets,
                pendingReview = prefs.getBoolean("pending_review", false),
                restoreNeeded = prefs.getBoolean("restore_needed", false)
            )
        }
        refreshEnv()
    }

    fun start(action: RunAction) {
        val inspectOnly = action == RunAction.INSPECT
        val rollbackOnly = action == RunAction.DISABLE_PRELOAD
        val restoreWarmBootOnly = action == RunAction.RESTORE_WARMBOOT
        val dropSnapshotOnly = action == RunAction.DROP_WBI_SNAPSHOT
        synchronized(lock) {
            if (!inFront || ui.value.running || job?.isCompleted == false) return
            if (ui.value.restoreNeeded) return
            if (action == RunAction.INSTALL && ui.value.pendingReview) return
            val id = ++generation
            resultJob?.cancel()
            resultJob = null
            observer = ResultObserver()
            val app = getApplication<Application>()
            // Stock rollback, warm-boot restore & WBI drop use the pure-Kotlin engine (keep MANUAL if chosen).
            val mode = if (rollbackOnly || restoreWarmBootOnly || dropSnapshotOnly) {
                if (ui.value.mode == InstallMode.MANUAL) InstallMode.MANUAL else InstallMode.SHIZUKU
            } else ui.value.mode
            val edition = ui.value.pluginEdition
            val dlMode = ui.value.downloadMode
            val customMirror = ui.value.customMirror
            val env = ui.value.env
            val modeLabel = when (action) {
                RunAction.INSTALL -> "插件安装（${edition.shortLabel}）"
                RunAction.INSPECT -> "仅检查插件状态"
                RunAction.DISABLE_PRELOAD -> "恢复原厂引导"
                RunAction.RESTORE_WARMBOOT -> "恢复原厂暖启动"
                RunAction.DROP_WBI_SNAPSHOT -> "清除 WBI 暖启动快照"
            }
            val engineLabel = when (mode) {
                InstallMode.SHIZUKU -> "Shizuku"
                InstallMode.ROOT -> "Root-1.3.3"
                InstallMode.MANUAL -> "免权限手动弹出"
            }
            val prefix = "ZV-E10 插件安装器 ${BuildConfig.VERSION_NAME} · $engineLabel · $modeLabel · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}"
            val front = { synchronized(lock) { inFront && id == generation } }

            ui.value = CheckUi(
                mode = mode,
                pluginEdition = edition,
                customPlugin = ui.value.customPlugin,
                downloadMode = dlMode,
                customMirror = customMirror,
                env = env,
                install = true,
                inspectOnly = inspectOnly,
                rollbackOnly = rollbackOnly,
                restoreWarmBootOnly = restoreWarmBootOnly,
                dropSnapshotOnly = dropSnapshotOnly,
                pendingReview = ui.value.pendingReview,
                restoreNeeded = ui.value.restoreNeeded,
                phase = when (mode) {
                    InstallMode.SHIZUKU -> Phase.SHIZUKU
                    InstallMode.ROOT -> Phase.ROOT_AUTH
                    InstallMode.MANUAL -> Phase.INST_PLUGIN
                },
                title = when (mode) {
                    InstallMode.SHIZUKU -> "正在检查 Shizuku 权限"
                    InstallMode.ROOT -> "正在检测 Root 权限"
                    InstallMode.MANUAL -> "免权限模式 · 准备中"
                },
                logs = listOf(prefix)
            )

            job = viewModelScope.launch(Dispatchers.IO) {
                val catalog = VersionCatalog.load(app)
                val manifest = try {
                    InstallManifest.loadLatest(app, dlMode, customMirror)
                } catch (e: ReleaseProblem) {
                    val adv = FailureGuide.build(mode, Phase.INST_PLUGIN, "安装清单版本不兼容", e.message.orEmpty(), false, false, env.suFound)
                    synchronized(lock) {
                        if (id == generation) {
                            ui.value = ui.value.copy(
                                phase = Phase.STOPPED,
                                title = "需要更新安装器",
                                detail = e.message.orEmpty(),
                                advice = adv,
                                logs = ui.value.logs + (e.message ?: "安装清单不兼容")
                            )
                        }
                    }
                    return@launch
                }
                if (mode == InstallMode.SHIZUKU || mode == InstallMode.MANUAL) {
                    val keys = SenserKeys.load(app)
                    val payload = CamSession.loadPayload(app)
                    val runner = InstallRun(
                        action = action,
                        bridge = PhoneBridge(),
                        mscPort = AndroidPort(app, foreground = front),
                        senserPort = AndroidSenserPort(app, foreground = front),
                        local = { volumes(app) },
                        listen = { DriveWatch.start(app, it) },
                        loadPlugin = { report -> downloadPhonePlugin(app, dlMode, customMirror, manifest, edition, report) },
                        keys = keys,
                        payload = payload,
                        catalog = catalog,
                        manifest = manifest,
                        backupDir = runCatching { File(app.noBackupFilesDir, "kemco_backup") }.getOrNull(),
                        manualEject = mode == InstallMode.MANUAL,
                        suFound = env.suFound,
                        front = front,
                        clock = SystemClock::elapsedRealtime,
                        pause = { delay(it) },
                        onFinish = { uncertain, _ ->
                            saveFlags(uncertain, prefs.getBoolean("restore_needed", false), inspectOnly)
                        },
                        emit = { next ->
                            synchronized(lock) {
                                if (id == generation) {
                                    val advice = if (next.running) null else storageAdvice(runCatching { volumes(app) }.getOrNull())
                                    ui.value = next.copy(
                                        pluginEdition = ui.value.pluginEdition,
                                        customPlugin = ui.value.customPlugin,
                                        downloadMode = ui.value.downloadMode,
                                        customMirror = ui.value.customMirror,
                                        env = ui.value.env,
                                        appUpdate = ui.value.appUpdate,
                                        appUpdateProgress = ui.value.appUpdateProgress,
                                        pendingReview = if (inspectOnly) ui.value.pendingReview else next.uncertain,
                                        logs = listOf(prefix) + next.logs,
                                        storageLine = advice
                                    )
                                    if (advice != null) observeResult(id)
                                }
                            }
                        }
                    )
                    synchronized(lock) {
                        if (id != generation) return@launch
                        activeShizuku = runner
                    }
                    try {
                        runner.run()
                    } finally {
                        synchronized(lock) { if (activeShizuku === runner) activeShizuku = null }
                    }
                } else {
                    val runner = RootRun(
                        inspectOnly = inspectOnly,
                        runtime = RootRuntimeManager(app),
                        loadPlugin = { report -> downloadPhonePlugin(app, dlMode, customMirror, manifest, edition, report) },
                        catalog = catalog,
                        manifest = manifest,
                        clock = SystemClock::elapsedRealtime,
                        onSessionStart = {
                            prefs.edit().putBoolean("restore_needed", true).apply()
                        },
                        onSessionEnd = { uncertain, restoreNeeded, _ ->
                            saveFlags(uncertain, restoreNeeded, inspectOnly)
                        },
                        emit = { next ->
                            synchronized(lock) {
                                if (id == generation) {
                                    val advice = if (next.running) null else storageAdvice(runCatching { volumes(app) }.getOrNull())
                                    ui.value = next.copy(
                                        pluginEdition = ui.value.pluginEdition,
                                        customPlugin = ui.value.customPlugin,
                                        downloadMode = ui.value.downloadMode,
                                        customMirror = ui.value.customMirror,
                                        env = ui.value.env,
                                        appUpdate = ui.value.appUpdate,
                                        appUpdateProgress = ui.value.appUpdateProgress,
                                        pendingReview = if (inspectOnly) ui.value.pendingReview else next.uncertain,
                                        logs = listOf(prefix) + next.logs,
                                        storageLine = advice
                                    )
                                    if (advice != null) observeResult(id)
                                }
                            }
                        }
                    )
                    synchronized(lock) {
                        if (id != generation) return@launch
                        activeRoot = runner
                    }
                    try {
                        runner.run()
                    } finally {
                        synchronized(lock) { if (activeRoot === runner) activeRoot = null }
                    }
                }
            }.also { task ->
                task.invokeOnCompletion { cause ->
                    synchronized(lock) {
                        if (cause != null && generation == id && ui.value.running) {
                            val msg = "操作已取消。若手机仍显示外接存储，等读写结束并安全弹出后再断线。"
                            val adv = FailureGuide.build(mode, ui.value.phase, "已停止", msg, ui.value.uncertain, ui.value.restoreNeeded, env.suFound)
                            ui.value = ui.value.copy(
                                phase = Phase.STOPPED, title = "已停止", detail = msg,
                                advice = adv, logs = ui.value.logs + msg
                            )
                        }
                    }
                }
            }
        }
    }

    fun confirmInstall() {
        synchronized(lock) {
            val token = ui.value.confirmToken ?: return
            activeShizuku?.confirm(token)
            activeRoot?.confirm(token)
        }
    }

    fun declineInstall() {
        synchronized(lock) {
            activeShizuku?.decline()
            activeRoot?.decline()
        }
    }

    fun confirmManualEject() {
        synchronized(lock) {
            activeShizuku?.confirmManualEject()
        }
    }

    fun stop() {
        synchronized(lock) {
            val old = ui.value
            if (!old.running || old.committing) return
            if (old.phase == Phase.INST_READY) {
                activeShizuku?.decline()
                activeRoot?.decline()
                return
            }
            activeRoot?.stop()
            job?.cancel()
        }
    }
}
