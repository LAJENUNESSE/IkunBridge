# T2 Room 数据层 — gradle 依赖合并说明

负责人：data-engineer（Agent A）
目标：让 Room + KSP 在 app 模块可用，并启用 schema 导出。

当前 kotlin 版本为 `2.2.10`，因此 KSP 必须用 `2.2.10-2.0.2`（与 kotlin 对齐）。

---

## 1) `gradle/libs.versions.toml`

### 在 `[versions]` 段新增

```toml
room = "2.7.1"
ksp = "2.2.10-2.0.2"   # 必须和 kotlin 版本对齐（当前 kotlin = "2.2.10"）
```

### 在 `[libraries]` 段新增

```toml
androidx-room-runtime = { group = "androidx.room", name = "room-runtime", version.ref = "room" }
androidx-room-ktx = { group = "androidx.room", name = "room-ktx", version.ref = "room" }
androidx-room-compiler = { group = "androidx.room", name = "room-compiler", version.ref = "room" }
```

### 在 `[plugins]` 段新增

```toml
ksp = { id = "com.google.devtools.ksp", version.ref = "ksp" }
```

---

## 2) `app/build.gradle.kts`

### `plugins { ... }` 块加一行

```kotlin
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)        // 新增
}
```

### `android { ... }` 块内（建议放在 `buildFeatures { ... }` 之后）加 KSP 配置

```kotlin
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
```

这样 Room 编译期会把 schema 写到 `app/schemas/com.ikunbridge.app.data.db.IkunBridgeDatabase/1.json`，配合 `@Database(exportSchema = true)` 使用。

### `dependencies { ... }` 块新增

```kotlin
implementation(libs.androidx.room.runtime)
implementation(libs.androidx.room.ktx)
ksp(libs.androidx.room.compiler)
```

---

## 3) 备注

- 不需要改 `settings.gradle.kts`（KSP 已通过 plugin alias 解析 portal）。
- 若 lead 整合时 ksp 插件版本与 kotlin 不匹配编译失败，去
  https://github.com/google/ksp/releases 找对应 kotlin = 2.2.10 的最新 ksp tag。
- schemas 目录会自动创建，可加入版本控制（用于未来 Room migration 测试）。
- `IkunBridgeApp.kt` 单例挂载不在本任务范围（lead 负责）。
