package com.ikunbridge.app.ptp

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * PTP 相机客户端统一接口，定义 WiFi（PTP/IP）和 USB（PTP-over-USB）
 * 两种传输层的公共操作。下游组件只依赖此接口，具体传输层由
 * [com.ikunbridge.app.IkunBridgeApp.activeClient] 动态切换。
 */
interface CameraClient : LiveViewSource {

    // ───────────────────────────────────────── 连接生命周期

    /** 连接到相机。成功返回 true，失败抛 [PtpException]。 */
    suspend fun connect(): Boolean

    /** 断开连接。幂等——重复调用安全。 */
    fun disconnect()

    // ───────────────────────────────────────── 可观察状态

    /** 异步事件流：拍照触发的 ObjectAdded、设备属性变更等。 */
    val events: SharedFlow<PtpEvent>

    /** 连接状态：DISCONNECTED → CONNECTING → CONNECTED / ERROR。 */
    val state: StateFlow<ConnectionState>

    /** 电量百分比 (0-100)；连接失败或未连接时为 null。 */
    val batteryLevel: StateFlow<Int?>

    /** 内存日志行，UI 可订阅实时显示。每个元素为单行 UTF-8 字符串。 */
    val logLines: SharedFlow<String>

    /** 相机型号名，连接成功后由握手过程填充。 */
    val cameraName: String

    // ───────────────────────────────────────── 存储

    /** 获取所有存储 ID（通常只有一个 SD 卡）。 */
    suspend fun getStorageIds(): List<Int>

    /** 获取指定存储的容量信息。 */
    suspend fun getStorageInfo(sid: Int): StorageInfo?

    // ───────────────────────────────────────── 对象浏览

    /** 获取相机上所有匹配格式的对象句柄列表。fmt=0 表示全部格式。 */
    suspend fun getHandles(fmt: Int = 0, assoc: Int = 0): List<Int>

    /** 获取对象元信息：文件名、大小、格式、拍摄时间。返回 null 表示获取失败。 */
    suspend fun getInfo(handle: Int): ObjectInfo?

    // ───────────────────────────────────────── 缩略图 / 预览

    /** 获取标准缩略图（~5KB 小图）。返回 null 表示该对象无缩略图。 */
    suspend fun getThumb(handle: Int): ByteArray?

    /** 获取 Nikon 大缩略图（~100KB）。仅 Nikon 机身有效；失败返回 null。 */
    suspend fun getLargeThumb(handle: Int): ByteArray?

    /** 获取 Nikon 可变尺寸预览图（VGA / FullHD / 8MP）。 */
    suspend fun getLssImage(handle: Int, size: Int = PtpIp.LSS_FULL_HD): ByteArray?

    // ───────────────────────────────────────── 原图下载

    /** 获取完整对象字节。NEF RAW 可能几十 MB，超时 300s。返回 null 表示失败。 */
    suspend fun getObject(handle: Int): ByteArray?

    /** 支持分段反馈的传输层报告已接收字节数和总字节数。 */
    suspend fun getObject(handle: Int, progress: ((Int, Int) -> Unit)?): ByteArray? = getObject(handle)

    /** 下载对象到本地文件。成功返回 true，失败（如文件系统写错误）返回 false。 */
    suspend fun downloadObject(handle: Int, dest: File): Boolean

    // ───────────────────────────────────────── 部分读取 / 删除

    /** 从指定偏移读取至多 maxBytes 字节。用于解析 EXIF MakerNote 等。 */
    suspend fun getPartialObject(handle: Int, offset: Int, maxBytes: Int): ByteArray?

    /** 删除相机上的对象。成功返回 true。 */
    suspend fun deleteObject(handle: Int): Boolean

    // ───────────────────────────────────────── 状态查询

    /** 解析最新 JPEG 的 Nikon MakerNote 获取总快门数。成功返回结构体，否则 null。 */
    suspend fun getShutterCount(): ShutterCountResult?

    /** 获取指定设备属性原始字节。propCode 见 [PtpIp.DPC_*]。 */
    suspend fun getDevicePropValue(propCode: Int): ByteArray?

    /** 获取电量百分比 (0-100)；失败返回 null。 */
    suspend fun getBatteryLevel(): Int?
}
