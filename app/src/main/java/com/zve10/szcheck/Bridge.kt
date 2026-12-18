package com.zve10.szcheck

import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

internal interface Bridge {
    suspend fun authorize(log: (String) -> Unit): Int
    suspend fun prepareDisks() {}
    suspend fun listing(): String
    suspend fun bindDisk(node: Node,target: Target)
    suspend fun counters(target: Target): List<Long>
    suspend fun eject(target: Target, finalGuard: () -> Unit)
    suspend fun bindRemount(node:Node,original:Target,target:Target) {
        throw LinkError("当前连接无法重新核实相机存储")
    }
    suspend fun ejectRemount(target:Target,finalGuard:()->Unit) {
        throw LinkError("当前连接不支持结束时弹出")
    }
    suspend fun portLocation(node: Node): String? = null
    fun checkSession()
}

internal fun parseStats(text: String): List<Long>? {
    val fields = text.trim().split(Regex("\\s+"))
    if (fields.size !in setOf(11,15,17)) return null
    return fields.map { field -> field.toLongOrNull()?.takeIf { it >= 0 } ?: return null }
}

/** One run per instance. Only fixed argument vectors, with no shell or user-supplied arguments. */
internal class PhoneBridge : Bridge {
    private lateinit var binder: IBinder
    private var uid = -1
    private var issued = false
    private var originalEjected:Target?=null
    private var remountTarget:Target?=null
    private var finishAttempted=false
    private var baseline = true
    private var allowAll = false
    private var useAll = false
    private var record: (String) -> Unit = {}
    private val noted=mutableSetOf<String>()
    private val mountPermission = "android.permission.MOUNT_UNMOUNT_FILESYSTEMS"
    private val usbPermission = "android.permission.MANAGE_USB"

    override suspend fun authorize(log: (String) -> Unit): Int = authorizeSession(log,true)

    // An independently authorized 0336 needs no storage or privileged USB operation.
    suspend fun authorizePortCheck(log:(String)->Unit): Int = authorizeSession(log,false)

    override suspend fun portLocation(node:Node):String? {
        val address=UsbTree.locationAddress(node) ?: return null
        val raw=execute(arrayOf("/system/bin/readlink","/sys/dev/char/$address"),
            "核对物理 USB 端口",optional=true)
        return UsbTree.location(node,raw)
    }

    private suspend fun authorizeSession(log:(String)->Unit,storage:Boolean): Int {
        record = log
        if (withTimeoutOrNull(3500L) {
                while (!Shizuku.pingBinder()) delay(100)
                true
            } != true) throw LinkError("未连接到 Shizuku","请先用无线调试启动 Shizuku，确认它正在运行后再检测。")
        binder = Shizuku.getBinder() ?: throw LinkError("Shizuku 已断开")
        val version = Shizuku.getVersion()
        log("Shizuku 服务 API $version")
        if (version < 11) throw LinkError("Shizuku 服务版本过低","请更新 Shizuku 后再检测。")
        if (Shizuku.checkSelfPermission() != PERMISSION_GRANTED) {
            val requestId = requests.incrementAndGet()
            val response = CompletableDeferred<Boolean>()
            val callback = Shizuku.OnRequestPermissionResultListener { code, result ->
                if (code == requestId) response.complete(result == PERMISSION_GRANTED)
            }
            Shizuku.addRequestPermissionResultListener(callback)
            try {
                log("等待 Shizuku 授权")
                Shizuku.requestPermission(requestId)
                if (withTimeoutOrNull(60000L) { response.await() } != true)
                    throw LinkError("未取得 Shizuku 授权","请在 Shizuku 的应用管理中检查授权。")
            } finally {
                Shizuku.removeRequestPermissionResultListener(callback)
            }
        }
        uid = Shizuku.getUid()
        if (uid != 0 && uid != 2000) throw LinkError("Shizuku 运行身份不受支持")
        checkSession()
        log("Shizuku 已授权 · ${if(uid==2000) "ADB" else "Root"} · UID $uid")
        if (uid == 2000) {
            val mount = Shizuku.checkRemotePermission(mountPermission) == PERMISSION_GRANTED
            val usb = Shizuku.checkRemotePermission(usbPermission) == PERMISSION_GRANTED
            log("ADB 存储卸载权限 $mount · USB 管理权限 $usb · 应用仍独立申请 USB 授权")
            if (storage && !mount) throw LinkError("系统未授予 ADB 卸载权限","这台手机当前无法通过 Shizuku 自动弹出存储。")
        } else log("当前为 Root 启动，不能据此判断免 Root 可用")
        val identity = execute(arrayOf("/system/bin/id", "-u"), "核对服务进程身份")
        if (identity.trim() != uid.toString()) throw LinkError("服务进程身份不一致")
        log("Shizuku 实际执行身份已复核")
        return uid
    }

    override fun checkSession() {
        // The SDK may cache a previously granted result. Ask the original server as well.
        val live = IShizukuService.Stub.asInterface(binder)
        if (!binder.pingBinder() || Shizuku.getBinder() != binder || live == null ||
            !live.checkSelfPermission() || live.uid != uid || Shizuku.getUid() != uid ||
            Shizuku.checkSelfPermission() != PERMISSION_GRANTED)
            throw LinkError("Shizuku 连接、身份或授权变化")
    }

    private suspend fun fromAll(): String? = Pairing.publicRows(
        execute(arrayOf("/system/bin/sm","list-volumes","all"),"核对系统卷列表",optional=true))

    override suspend fun listing(): String {
        // Some system tools return an empty filtered view. A fallback must have a
        // verified empty pre-attach baseline of its own and stay pinned once selected.
        if (useAll) return fromAll() ?: throw LinkError("系统卷列表无法继续核对")
        val normal=execute(arrayOf("/system/bin/sm","list-volumes","public"),"读取外接存储")
        if (Pairing.rows(normal).isNotEmpty()) {
            allowAll=false
            baseline=false
            return normal
        }
        if (baseline) {
            baseline=false
            val other=fromAll()
            allowAll=other!=null && other.isEmpty()
            record(if(other==null) "系统完整卷列表格式不可确认，仅使用公开卷查询"
                else "接线前已交叉核对系统卷列表")
            return other ?: normal
        }
        if (allowAll) {
            val other=fromAll()
            if (!other.isNullOrEmpty()) {
                useAll=true
                record("公开卷查询为空，改用接线前已核对的系统卷列表")
                return other
            }
        }
        return normal
    }

    private val binding=DiskBinding(
        { args -> execute(args,"查询系统存储归属",optional=true,
            large=args.last()=="/proc/partitions" || args.last()=="/proc/diskstats") },
        { execute(arrayOf("/system/bin/dumpsys","-t","4","mount"),"核对 Android 存储映射",optional=true,large=true) },
        { record(it) },
        {
            // Never convert a failed command into an empty pre-attach disk list.
            try { execute(arrayOf("/system/bin/sm","list-disks"),"核对系统磁盘列表") }
            catch (_:LinkError) { checkSession(); null }
        }
    )
    override suspend fun prepareDisks()=binding.prepare()
    override suspend fun bindDisk(node:Node,target:Target) = binding.bind(node,target)
    override suspend fun counters(target:Target) = binding.counters(target)

    override suspend fun eject(target: Target, finalGuard: () -> Unit) {
        check(!issued)
        unmount(target) {
            check(!issued)
            finalGuard()
            issued=true
        }
        originalEjected=target
    }

    override suspend fun bindRemount(node:Node,original:Target,target:Target) {
        if(!issued || originalEjected!=original || remountTarget!=null || finishAttempted)
            throw LinkError("未确认本次首次弹出，拒绝再次弹出")
        checkSession()
        binding.bindRemount(node,original,target)
        remountTarget=target
    }

    override suspend fun ejectRemount(target:Target,finalGuard:()->Unit) {
        if(!issued || originalEjected==null || remountTarget!=target || finishAttempted)
            throw LinkError("未核实重新挂载的相机存储，或已请求结束弹出")
        finishAttempted=true
        unmount(target,finalGuard)
    }

    private suspend fun unmount(target:Target,finalGuard:()->Unit) {
        binding.requireVerified(target)
        if (uid==2000 && Shizuku.checkRemotePermission(mountPermission)!=PERMISSION_GRANTED)
            throw LinkError("存储卸载权限已失效")
        execute(arrayOf("/system/bin/sm","unmount",target.id),"请求系统弹出", timeout=18000L) {
            checkSession()
            finalGuard()
        }
    }

    // Use the permission-enforcing Shizuku AIDL service. No reflection, no local su,
    // no dynamic script. A server without remote-process support fails closed.
    private suspend fun execute(args: Array<String>, action: String, optional: Boolean=false,
                                timeout: Long=6500, large:Boolean=false, guard: () -> Unit = {}): String = coroutineScope {
        checkSession()
        val service = IShizukuService.Stub.asInterface(binder) ?: throw LinkError("无法使用 Shizuku 服务")
        currentCoroutineContext().ensureActive()
        guard()
        val process = try { service.newProcess(args,null,null) }
            catch (e: Exception) { throw LinkError("$action 失败 · ${e.javaClass.simpleName}","Shizuku 未能启动系统工具。请保留日志。") }
            ?: throw LinkError("Shizuku 未返回系统进程")
        val end = SystemClock.elapsedRealtime()+timeout
        var finished = false
        try {
            // dumpsys can exceed the pipe buffer. Drain it while the command runs,
            // retain only a bounded prefix in memory, and never log any raw fields.
            val report=if(large) async(Dispatchers.IO) { drainReport(process.inputStream) } else null
            while (process.alive()) {
                if (SystemClock.elapsedRealtime()>=end) throw LinkError("$action 超时")
                delay(60)
            }
            finished=true
            val rc = process.exitValue()
            val out = report?.await() ?: readSmall(process.inputStream)
            val err = readSmall(process.errorStream)
            checkSession()
            if (rc!=0 || err.isNotBlank()) {
                val reason=when {
                    err.contains("Permission",ignoreCase=true) || err.contains("SecurityException") -> "权限受限"
                    rc!=0 -> "退出码 $rc"
                    else -> "返回了异常信息"
                }
                if (optional) {
                    val source=when {
                        args[0].endsWith("/dumpsys") -> "Android 存储报告"
                        args.last()=="/proc/self/mountinfo" -> "原始挂载记录"
                        args.last().startsWith("/sys/dev/block/") -> "块设备链接"
                        args.last().startsWith("/sys/dev/char/") -> "USB 设备链接"
                        args.last().endsWith("/idProduct") -> "USB 端口信息"
                        args.last()=="/proc/partitions" -> "内核分区表"
                        args.last()=="/proc/diskstats" -> "内核磁盘计数表（diskstats）"
                        args.last().endsWith("/stat") && args.last().startsWith("/sys/class/") -> "设备计数文件（class/stat）"
                        args.last().endsWith("/stat") -> "整盘计数文件（block/stat）"
                        else -> action
                    }
                    if(reason=="权限受限" && noted.add(source)) record("$source · 系统拒绝读取")
                    return@coroutineScope ""
                }
                throw LinkError("$action 未通过 · $reason")
            }
            out
        } finally {
            if (!finished) runCatching { process.destroy() }
        }
    }

    private fun drainReport(fd:ParcelFileDescriptor?):String {
        if(fd==null) return ""
        return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { input ->
            val out=StringBuilder()
            val part=CharArray(4096)
            val limit=128*1024
            var complete=false
            while(true) {
                val n=input.read(part)
                if(n<0) break
                if(!complete && out.length<limit) {
                    out.append(part,0,n)
                    val pos=out.indexOf("\nRecords:",(out.length-n-10).coerceAtLeast(0))
                    if(pos>=0) {
                        out.setLength(pos+9)
                        complete=true
                    }
                }
            }
            if(!complete && out.length>=limit) "" else out.toString()
        }
    }

    private fun readSmall(fd: ParcelFileDescriptor?): String {
        if (fd==null) throw LinkError("Shizuku 进程输出不可用")
        return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { reader ->
            val buf=CharArray(4096)
            var count=0
            while (count<buf.size) {
                val n=reader.read(buf,count,buf.size-count)
                if(n<0) break
                count+=n
            }
            if(count==buf.size) throw LinkError("系统工具输出过长")
            String(buf,0,count)
        }
    }

    private companion object { val requests = AtomicInteger(2200) }
}
