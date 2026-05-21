# DataStore 依赖追加（T1 settings-engineer 提交，lead 负责合并）

> 注意：T2 也会改 `libs.versions.toml` 和 `app/build.gradle.kts`（Room/KSP）。本文件只描述 T1 需要追加的行，lead 合并时和 T2 的 diff 一起处理即可，互不重叠。

## `gradle/libs.versions.toml`

### `[versions]` 段追加

```toml
datastore = "1.1.7"
```

### `[libraries]` 段追加

```toml
androidx-datastore-preferences = { group = "androidx.datastore", name = "datastore-preferences", version.ref = "datastore" }
```

### `[plugins]` 段

无需追加。

## `app/build.gradle.kts`

### `dependencies { ... }` 块追加一行

```kotlin
implementation(libs.androidx.datastore.preferences)
```

没有新的 plugin / kapt / ksp 需求，无需改 `plugins {}` 块。

## `IkunBridgeApp.kt`（lead 负责改，T1 不动）

为了让 `SettingsViewModel` 能通过 `(application as IkunBridgeApp).settingsRepository` 拿到单例，需要把仓库挂到 Application 上：

```kotlin
import com.ikunbridge.app.data.settings.SettingsRepository

class IkunBridgeApp : Application() {

    lateinit var cameraClient: Z30Client
        private set

    lateinit var settingsRepository: SettingsRepository   // 新增
        private set

    override fun onCreate() {
        super.onCreate()
        cameraClient = Z30Client(applicationContext)
        settingsRepository = SettingsRepository(applicationContext)   // 新增
    }
}
```

## `AppNavigation.kt`（lead 负责改）

- 在 `Routes` 加：`const val SETTINGS = "settings"`
- 新增 composable 路由：
  ```kotlin
  composable(Routes.SETTINGS) {
      SettingsScreen(onBack = { navController.popBackStack() })
  }
  ```
- 在 Gallery 的 TopAppBar `actions` 加一个 `IconButton`（Icons.Filled.Settings），点击 `navController.navigate(Routes.SETTINGS)`。

## 校验清单（lead 合并后跑）

1. `./gradlew :app:assembleDebug` 编译通过
2. 启动 → 进入 Gallery → 顶栏点设置图标 → 切换 Switch、改列数、SAF 选目录 → 杀进程重启 → 设置值保留
3. SAF 选目录后 `adb shell run-as com.ikunbridge.app cat files/datastore/ikun_settings.preferences_pb | strings` 能看到 `content://...` uri
