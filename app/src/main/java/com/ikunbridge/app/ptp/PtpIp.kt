package com.ikunbridge.app.ptp

import java.io.File

object PtpIp {
    const val OP_Imu = 0x9FE0
    // PTP/IP 包类型
    const val PKT_INIT_CMD_REQ = 1
    const val PKT_INIT_CMD_ACK = 2
    const val PKT_INIT_EVT_REQ = 3
    const val PKT_INIT_EVT_ACK = 4
    const val PKT_INIT_FAIL = 5
    const val PKT_OP_REQ = 6
    const val PKT_OP_RESP = 7
    const val PKT_EVENT = 8
    const val PKT_START_DATA = 9
    const val PKT_DATA = 10
    const val PKT_END_DATA = 12
    const val PKT_PROBE_REQ = 13
    const val PKT_PROBE_RESP = 14

    // PTP 操作码
    const val OP_GetDeviceInfo = 0x1001
    const val OP_OpenSession = 0x1002
    const val OP_CloseSession = 0x1003
    const val OP_GetStorageIDs = 0x1004
    const val OP_GetStorageInfo = 0x1005
    const val OP_GetObjectHandles = 0x1007
    const val OP_GetObjectInfo = 0x1008
    const val OP_GetObject = 0x1009
    const val OP_GetThumb = 0x100A
    const val OP_DeleteObject = 0x100B
    const val OP_SetDevicePropValue = 0x1016
    const val OP_GetDevicePropDesc = 0x1014
    const val PROP_WB = 0x5005
    const val PROP_MOVIE_WB = 0xD23A
    const val PROP_WB_TEMP = 0xD01E
    const val OP_NikonApplicationMode = 0x9435
    const val PROP_APPLICATION_MODE = 0xD1F0
    const val PROP_MOVIE_BLOCK = 0xD0A4
    const val OP_NikonMfDrive = 0x9204
    const val OP_NikonStartMovie = 0x920A
    const val OP_NikonEndMovie = 0x920B
    const val EV_NikonMovieStart = 0xC10A
    const val EV_NikonMovieComplete = 0xC108
    const val EV_NikonMovieInterrupted = 0xC105
    const val PROP_LV_SELECTOR = 0xD1A6
    const val PROP_LV_SIZE = 0xD1AC
    const val PROP_LV_COMPRESSION = 0xD1BC
    const val OP_GetDevicePropValue = 0x1015
    const val OP_GetPartialObject = 0x101B
    const val OP_NikonCaptureCard = 0x9207
    const val OP_NikonDeviceReady = 0x90C8
    const val OP_NikonChangeAfArea = 0x9205
    const val OP_NikonAfDrive = 0x90C1
    const val OP_NikonStartLiveView = 0x9201
    const val OP_NikonEndLiveView = 0x9202
    const val OP_NikonGetLiveViewImage = 0x9203
    const val OP_NikonGetLiveViewImageEx = 0x9428
    fun isLiveFrame(op: Int) = op == OP_NikonGetLiveViewImage || op == OP_NikonGetLiveViewImageEx
    const val OP_NikonGetLargeThumb = 0x90C4
    const val OP_NikonGetLssImage = 0x9522

    // 设备属性码
    const val DPC_BatteryLevel = 0x5001

    // 事件码
    const val EVT_ObjectAdded = 0x4002
    const val EVT_ObjectRemoved = 0x4003
    const val EVT_StoreAdded = 0x4004
    const val EVT_StoreRemoved = 0x4005
    const val EVT_DevicePropChanged = 0x4006
    const val EVT_CaptureComplete = 0x400D

    // 响应码
    const val RC_OK = 0x2001
    const val RC_NIKON_INVALID_STATUS = 0xA004
    const val RC_SESSION_NOT_OPEN = 0x2003
    const val RC_SESSION_ALREADY_OPEN = 0x201E

    // 图像格式
    const val FMT_JPEG = 0x3801
    const val FMT_RAW = 0x3000
    const val FMT_ASSOCIATION = 0x3001

    // LSS 预览尺寸
    const val LSS_AUTO = 0
    const val LSS_VGA = 1
    const val LSS_FULL_HD = 3
    const val LSS_8MP = 4
}

data class PtpEvent(
    val code: Int,
    val transactionId: Int,
    val params: List<Int>
) {
    val firstHandle: Int? get() = params.firstOrNull()
}

data class ObjectInfo(
    val handle: Int,
    val format: Int,
    val size: Long,
    val filename: String,
    val captureDateMillis: Long? = null
) {
    val isJpeg: Boolean get() = format == PtpIp.FMT_JPEG
    val isRaw: Boolean get() = format == PtpIp.FMT_RAW
    val isFolder: Boolean get() = format == PtpIp.FMT_ASSOCIATION
}

data class StorageInfo(
    val storageId: Int,
    val maxCapacity: Long,
    val freeSpace: Long,
    val freeImages: Int
)

data class ShutterCountResult(
    val total: Int,
    val filename: String,
    val handle: Int
)

class PtpException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED, ERROR }
