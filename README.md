# IkunBridge

[Z 30 监看性能实测与 V13 验收步骤](docs/Z30-monitor.md)

尼康 Z30 PTP/IP Android 客户端。通过 Wi-Fi 直连相机 `192.168.1.1:15740`，浏览相册、下载原图、监听拍照事件、查询电量与快门数。

## 功能

- 浏览相机相册，瀑布流缩略图（160×120 自动拉取，可选 ~100KB 大缩略图 / VGA / FullHD / 8MP 多档预览）
- 单张 / 多张原图下载到 SAF 选定目录，可选 GPS 写入 EXIF
- 实时事件监听：拍照触发 ObjectAdded，自动入库 + 拉缩略图 + 可选自动下载原图
- 顶栏与保活通知显示电量百分比（连接成功立即查询 + 每 30 秒刷新）
- 设置 → 相机工具：查询总快门数（从最新 JPEG 的 MakerNote 解析，只读不删）
- 前台服务保活，断网 / 休眠不丢连接

## 使用

1. 相机开机并打开 Wi-Fi 模式
2. 手机连上相机发出的 SSID
3. 打开 IkunBridge，点 "连接相机"

## 编译

```bash
./gradlew assembleDebug          # debug APK
./gradlew installDebug           # 装到当前设备
./gradlew :app:lint              # lint
./gradlew :app:test              # 单元测试
```

Release 需要先 export 自签密钥密码：

```bash
export IKUNBRIDGE_KEYSTORE_PWD=...
export IKUNBRIDGE_KEY_PWD=...
./gradlew assembleRelease        # app/build/outputs/apk/release/app-release.apk
```

`release.keystore` 不入版本控制，首次自签密钥：

```bash
keytool -genkey -v -keystore release.keystore -alias ikunbridge \
    -keyalg RSA -keysize 2048 -validity 36500
```

## 工具链

- AGP 9.2.0 / Kotlin 2.2.10 / Compose BOM 2026.02.01
- JDK 11
- minSdk 33 / targetSdk 36 / compileSdk 36.1
- Release 开启 R8 full mode + resource shrinking，APK ~3 MB

## 关键技术点

- **Wi-Fi 网络绑定**：所有 PTP socket 走 `Network.bindSocket()` 强制绑定到 Wi-Fi `Network`，否则 Android "智能网络切换" 会把 `192.168.1.1` 流量送到移动数据，连不上相机。
- **双 socket 设计**：命令通道（op req/resp + data 分段）与事件通道（异步 event push）分离。事件通道每 8 秒发一次 `PKT_PROBE_REQ`，否则相机端 10s 超时主动断连。
- **协议常量**：集中在 `app/src/main/java/com/ikunbridge/app/ptp/PtpIp.kt`。
- **MakerNote 解析**：`androidx.exifinterface` 读不到 MakerNote 内层 tag，`data/exif/NikonMakerNoteParser.kt` 纯字节手解 `JPEG → APP1 → TIFF → ExifIFD → MakerNote → 内嵌 TIFF → IFD0 → tag 0x00A7 (TotalShutterReleases)`。

## 权限

- `INTERNET` / `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` / `CHANGE_WIFI_STATE`：连相机 Wi-Fi
- `POST_NOTIFICATIONS`：前台服务保活通知
- `ACCESS_FINE_LOCATION`：可选，仅在开启 "GPS 写入 EXIF" 时索取

## 架构

- Compose + Navigation Compose 单 Activity 多屏
  - `ConnectionScreen` → `GalleryScreen` → `PhotoDetailScreen`，附 `SettingsScreen`
- `Z30Client` 作为单例由 `IkunBridgeApp` 持有，跨屏共享 PTP 连接
- 每屏配套 `*ViewModel`，UI 状态通过 `StateFlow` 暴露
- Room 持久化照片元数据，DataStore 持久化用户设置
