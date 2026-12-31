# Plugin Example（插件模板）

最小的可运行插件，用来演示插件系统的全部约定。开新插件时直接复制整个目录。

## 使用步骤

```bash
cp -r box-plugins/plugin-example box-plugins/plugin-myplugin
```

然后改四处：

| 位置 | 改成 |
| --- | --- |
| `build.gradle` 的 `ext.pluginId` | 新插件 id，如 `myplugin` |
| `build.gradle` 的 `android.namespace` | 你的包名 |
| `src/main/java/com/example/plugin/` 目录名与 `package` 语句 | 你的包名 |
| `src/main/plugin/boxplugin.json` 的 `id` / `name` / 三个 `*EntryClass` | 新 id、显示名、入口全类名 |

再把新模块 `include` 进 `box-plugins/settings.gradle`（照抄 `:plugin-example` 那组，并加 `project(':plugin-myplugin').projectDir = file('plugin-myplugin')`）。

有 native 代码时还要同步 `native-lib.cpp` 里的 JNI 符号名
（`Java_<包名下划线化>_NativeBridge_native_1hello`）与 `CMakeLists.txt` 的 `add_library` 名。

## 构建

```bash
cd box-plugins
./gradlew :plugin-example:packagePlugin
```

产物：`box-plugins/plugin-example/build/outputs/plugin/example.zip`。

```
boxplugin.json
classes.dex
lib/arm64-v8a/libexample.so
```

需要「构建 + 推到设备 /sdcard」时，照 `box-plugins/kirito-build-install.sh` 复制一份
`box-plugins/<id>-build-install.sh` 并改掉模块名与 zip 名即可。

从宿主 App 的插件管理页导入；新导入的插件在宿主进程与虚拟客户端进程**下次启动**时加载。

## 三个进程入口

插件会在三种进程里被加载，`boxplugin.json` 为每种进程各留一个入口字段，**都可空**，
但至少要有一个（宿主 `PluginManager.readDescriptor` 会拒绝三者全空的插件）：

| 字段 | 进程 | `ProcessType` | 能做什么 |
| --- | --- | --- | --- |
| `clientEntryClass` | 虚拟应用进程（`:p0`…） | `BAppClient` | 拿访客包名 / 进程名 / `Application`，hook 访客的类。**绝大多数插件只写这个** |
| `mainEntryClass` | 宿主主进程 | `Main` | 唯一有 UI 的进程：`PluginApi.registerUi(...)` 注册管理界面、读写插件私有数据 |
| `serviceEntryClass` | 服务进程 `:black` | `Server` | 承载宿主全部 binder 服务的地方，参与系统服务代理 / 进程管理才需要 |

宿主按**当前进程类型**只实例化对应的那一个入口类（`PluginDescriptor.getEntryClass`），
其余入口在那个进程里根本不会被 `loadClass`。所以同一个插件在主进程与虚拟应用进程里是
**两个不同的对象**，静态状态不共享。

## 这个模板展示了什么

- `ClientEntry` / `MainEntry` / `ServiceEntry` 三个入口，各自只处理本进程的事：
  `ClientEntry` 加载 native 并打印访客事件，`MainEntry` 注册一块纯代码界面，
  `ServiceEntry` 只打印 `ON_SERVICE_INIT`。
- `NativeBridge` 从 `PluginApi#getPluginDir()` 下的 `lib/arm64-v8a/` 里 `System.load`
  自带 so —— 验证「native 库随 zip 下发、onLoad 时加载」链路。
- `MainEntry.DemoUiPage` 演示插件界面：纯代码建 View，通过 `PluginHost` 选文件 / 弹 Toast。

## 四条硬约定

1. **只用 `compileOnly` 依赖宿主模块。** 插件 dex 跑在宿主的 `DexClassLoader` 里，若把
   `box-share` / `box-client` / `box-native` 打进插件，就会出现两份 `BlackBoxPlugin`，
   与宿主 `PluginManager` 的类型不匹配，加载时抛异常。
2. **不能混淆。** 宿主按 `boxplugin.json` 的入口类名**字符串**反射加载，
   `minifyEnabled` 必须恒为 `false`（`gradle/plugin-common.gradle` 已固定）。
3. **插件 id 必须等于 zip 文件名。** `PluginManager` 会校验，不一致直接拒绝加载。
4. **配置别写进 `getPluginDir()`。** 那个目录每次插件升级都会被整个删掉重建；要持久化
   就用 `PluginApi#getPluginDataDir()`（`<virtual>/cache/plugin-data/<id>/`，升级不清空）。

## 接口

API version 严格等于 `2`（见 `PluginManager.API_VERSION`）。1 版插件（用 `mainClass` +
`onLoad(File)`）会被直接拒绝，需要重新打包。

入口接口：

```java
public interface BlackBoxPlugin {
    boolean onLoad(PluginApi api);                       // false = 本进程不需要这个插件
    default void onEvent(PluginEvent event, Object... args) { }
}
```

`PluginApi`（在 `Bcore/box-share/src/main/java/xin/micro/blackbox/share/plugins/PluginApi.java`）
提供：`getPluginId()`、`getPluginDir()`、`getPluginDataDir()`、`getVirtualRoot()`、
`getHostContext()`、`getProcessType()`、`isMainProcess()` / `isClientProcess()` /
`isServerProcess()`、`getHostPackageName()`、`getDescriptor()`、`registerUi(PluginUiPage)`。

`PluginEvent` 的参数约定：

| 事件 | 派发进程 | args |
| --- | --- | --- |
| `ON_MAIN_PROCESS_INIT` | Main | `[0]` 宿主 `Context` |
| `ON_SERVICE_INIT` | Server | `[0]` 本进程 `Context` |
| `ON_CLIENT_INIT` | BAppClient | `[0]` `ClientConfig` |
| `ON_CLIENT_BIND_APPLICATION` | BAppClient | `[0]` 包名，`[1]` 进程名 |
| `BEFORE_APPLICATION_CREATE` | BAppClient | `[0]` 包名，`[1]` 进程名，`[2]` 访客 `ClassLoader`，`[3]` 访客 `ApplicationInfo` |
| `AFTER_APPLICATION_CREATE` | BAppClient | `[0]` 包名，`[1]` 进程名，`[2]` 访客 `Application` |
| `ON_PREPARE_PROXY` | BAppClient | `[0]` 代理 `Class`，`[1]` 真实 `Class` |

要访问访客 APK 的类必须用 `BEFORE_APPLICATION_CREATE` / `AFTER_APPLICATION_CREATE` 给的
访客 `ClassLoader`。**`BEFORE_APPLICATION_CREATE` 是装 Xposed 类框架的唯一正确时机**
（晚于 `makeApplication` 就错过 `attachBaseContext`），见 `box-plugins/plugin-xposed`。

插件**没有 unload 回调**；`onLoad` 返回 `false` 会被宿主直接丢弃且不重试。
