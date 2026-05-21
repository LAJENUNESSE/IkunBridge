# ===== 通用：保留泛型与注解 =====
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepattributes RuntimeVisibleTypeAnnotations
-keepattributes AnnotationDefault

# ===== 崩溃栈可读（行号必留，源文件名隐藏） =====
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ===== Kotlin 协程 =====
-dontwarn kotlinx.coroutines.debug.**
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlin.coroutines.SafeContinuation {
    volatile <fields>;
}

# ===== Compose runtime keep 由 AGP consumer-rules 自动注入 =====
# 不要手写 @Composable keep，会抑制 R8 对未引用 Composable 的树摇

# ===== Room：实体、Dao、Database、生成的 _Impl 必须保留 =====
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-keepclassmembers class * {
    @androidx.room.* <methods>;
}
-keep class com.ikunbridge.app.data.db.PhotoMetaEntity { *; }
-keep class com.ikunbridge.app.data.db.SyncStateEntity { *; }
-keep class com.ikunbridge.app.data.db.PhotoMetaDao { *; }
-keep class com.ikunbridge.app.data.db.IkunBridgeDatabase { *; }
-keep class com.ikunbridge.app.data.db.*_Impl { *; }

# ===== ViewModel:全成员保留 =====
# 只 keep 构造器时,R8 会剔除 Kotlin 默认参数 $default 桥接,
# 导致手势/异步回调里带默认参数的方法调用 NoSuchMethodError
# (例:GalleryViewModel.setColumnCount 缩放手势闪退)
-keep class com.ikunbridge.app.**.*ViewModel { *; }

# ===== PTP socket:无反射、无序列化,可随便混淆 =====
# Z30Client / PtpIp 等不需要 keep

# ===== 抑制无关警告 =====
-dontwarn org.jetbrains.annotations.**
-dontwarn javax.annotation.**
-dontwarn java.beans.**
