
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# 插件 ABI 与加载器：宿主按 boxplugin.json 里的入口类名字符串反射加载，
# 插件侧又按这些类型做 instanceof 判定，名字一改就全部失效。
-keep class xin.micro.blackbox.share.plugins.** { *; }
-keep class xin.micro.blackbox.lsplant.** { *; }

# native binder 拦截：native 侧（box-native/src/main/jni/binder/binder_java.c）按
# 类名 + 方法名 + 方法签名三者硬编码调用 NativeBinderInterceptor.onTransact，
# R8 改名或改签名就是 NoSuchMethodError。
#
# onTransact 的方法名与参数顺序被 native 的 methodID 缓存固定住，不要重命名它。
# NativeBinderRegistry$Interface 也一并保留：它握着 code→方法名 / 方法名→Method 的冻结表。
-keep class xin.micro.blackbox.client.hook.NativeBinderInterceptor { *; }
-keep class xin.micro.blackbox.client.hook.NativeBinderRegistry { *; }
-keep class xin.micro.blackbox.client.hook.NativeBinderRegistry$Interface { *; }
# NativeBinderInterceptors 按类名/方法名逐个调 `XxxStub.register()`，并且它本身由
# NativeBinderInterceptor.onTransact → NativeBinderRegistry 路径引用；整个 binder 子包保留。
# 另外：全部服务 stub 的 hook 类（在 proxies.* 下的 `BinderMethodHook` 子类）带 ThreadLocal
# 状态、按 `returnsNullResult()` 覆写判定，R8 合并/改名字会破坏 `beforeHook` 的覆写关系 ——
# 因此保留所有 `BinderMethodHook` 子类的实现。`-keep members` 会连带影响不到 hook 实例的
# 布局，所以直接按「保留 hook 子类」的粒度来做。
-keep class xin.micro.blackbox.client.hook.binder.** { *; }
-keep class * extends xin.micro.blackbox.client.hook.BinderMethodHook { *; }
# IPackageManager 的 native 拦截登记：`PackageManagerStub.register()` 里构造了约 64 个
# hook 实例并交给 NativeBinderRegistry；R8 把带 state 的 hook 类（VirtualOnlyHook /
# ReplaceFirstPkgHook 等）合并或改名会破坏 `ThreadLocal` 判定与 `beforeHook` 的覆写关系。
-keep class xin.micro.blackbox.client.hook.proxies.pm.PackageManagerStub { *; }
-keep class xin.micro.blackbox.dexkit.** { *; }

# Xposed 支持已经搬进 plugins/plugin-xposed 插件，宿主 APK 里不再有
# de.robv.android.xposed.* —— 插件不跑 R8（见 gradle/plugin-common.gradle），
# 所以这些名字天然不会被混淆，不需要在这里 keep。

# Xposed 模块的类加载器对「非框架类」是子优先（XposedModuleClassLoader），但模块
# 没打包的依赖仍然会回退到宿主。宿主 APK 里的 Kotlin 标准库如果被 R8 改了名
# （典型：kotlin.jvm.internal.Intrinsics.e(...)），模块按官方签名调用就会
# NoSuchMethodError。Xposed 模块绝大多数是用 Kotlin 写的，因此必须把 stdlib 的
# 公开 API 名字保留下来 —— 否则任何「不打包 kotlin、直接用宿主那份」的模块必挂。
-keep class kotlin.jvm.internal.** { *; }
-keep class kotlin.jvm.functions.** { *; }
-keep class kotlin.Metadata { *; }
-keep class kotlin.Unit { *; }
-keep class kotlin.Result { *; }
-keep class kotlin.Pair { *; }
-keep class kotlin.Triple { *; }
-keep class kotlin.Lazy { *; }
-keep class kotlin.ranges.** { *; }
-keep class kotlin.text.** { *; }
-keep class kotlin.collections.** { *; }
-keep class kotlin.sequences.** { *; }
-keep class kotlin.coroutines.** { *; }
-keep class kotlin.properties.** { *; }
-keep class kotlin.io.** { *; }
-keep class kotlin.math.** { *; }
# 协程库同理（模块常用 kotlinx.coroutines）
-keep class kotlinx.coroutines.** { *; }
-keep interface kotlinx.coroutines.** { *; }

-keep class xin.micro.blackbox.client.hook.provider.** { *; }
-keep class xin.micro.blackbox.client.VMCore { *; }
-keep class xin.micro.blackbox.client.stub.** { *; }
-keep class mirror.** { *; }

-keep class android.accounts.** { *; }
-keep class android.app.** { *; }
-keep class android.content.** { *; }
-keep class android.database.** { *; }
-keep class android.location.** { *; }
-keep class android.net.** { *; }
-keep class android.os.** { *; }
-keep class com.android.internal.** { *; }

-keep class xin.micro.blackbox.BlackBoxCore { *; }
-keep class xin.micro.blackbox.entity.** { *; }

# native link：JNI 按类名/方法名/签名查找，R8 改名后 FindClass / GetMethodID 都会失败。
-keep class xin.micro.blackbox.server.link.LinkNative { *; }
-keep class xin.micro.blackbox.server.link.LinkEncapsulation { *; }
-keep class xin.micro.blackbox.server.link.BLinkManagerService { *; }
-keep class xin.micro.blackbox.server.link.ILinkManager { *; }
-keep class xin.micro.blackbox.server.link.ILinkManager$Stub { *; }
-keep class xin.micro.blackbox.server.link.ILinkManager$Stub$Proxy { *; }
