# Android 调试与构建经验（WildCard 名片项目）

> 记录于 2026-12-22，供后续 Agent 快速复用，避免重复踩坑。

## 1. 本机环境

- 项目路径：`e:\Projects\WildCard\android`
- ADB 路径：`E:\Android\Sdk\platform-tools\adb.exe`
- SDK 路径：`E:\Android\Sdk`（见 `android/local.properties`）
- App 包名：`wolf.astell.namecard`
- 入口 Activity：`wolf.astell.namecard/.MainActivity`
- 测试设备：`9d4c9e28`（model `23117RK66C`，device `manet`）
- 屏幕：物理 1440×3200，系统 override 1080×2400；`input tap` 等坐标要按 override 尺寸算
- 系统 Shell 是 PowerShell 5，使用 `Select-String`、`Select-Object`，不要用 `grep/find/head`

## 2. 构建与安装

本机默认没有 `java`，Gradle 会报 `JAVA_HOME is not set`。使用：

```powershell
$env:JAVA_HOME='D:\Java\OpenJDK'   # Microsoft OpenJDK 17.0.1
cd e:\Projects\WildCard\android
.\gradlew.bat :app:assembleDebug --offline
```

安装到手机：

```powershell
& 'E:\Android\Sdk\platform-tools\adb.exe' install -r 'e:\Projects\WildCard\android\app\build\outputs\apk\debug\app-debug.apk'
```

- 构建后一定要真正执行 `install -r`，只做编译不会更新手机。
- 安装后如果 App 仍在前台，建议 `am force-stop` 再启动，避免旧进程/旧 View 缓存：
  ```powershell
  adb shell am force-stop wolf.astell.namecard
  adb shell am start -n wolf.astell.namecard/.MainActivity
  ```
- 碰到离奇的 `AbstractMethodError`、类不匹配，先执行一次 clean 再装：
  ```powershell
  .\gradlew.bat clean :app:assembleDebug --offline
  ```

## 3. 查崩溃 / 日志

优先看 crash buffer，不要只看普通 logcat：

```powershell
adb logcat -b crash -d -v time | Select-Object -Last 150
```

只看本项目进程：

```powershell
adb logcat -d -t 400 -v brief | Select-String -Pattern 'wolf.astell.namecard|Shika|AndroidRuntime' -Context 2,8
```

经验：
- Kotlin 接口里新增带默认实现的方法后，如果旧匿名实现类没有重新编译，运行时可能出现
  `java.lang.AbstractMethodError: abstract method "...onXxx(...)"`。
  规避方式：优先用可空函数属性回调（如 `var listener: ((...) -> Unit)? = null`），或新增方法后 clean build。
- 本机 `adb install` 时小米安全中心可能弹安装确认；之前多次出现过 `com.miui.securitycenter` 的报错，与本 App 无关。

## 4. Camera2 相关

- 查询设备摄像头能力：
  ```powershell
  adb shell dumpsys media.camera | Select-String -Pattern 'aeAvailableTargetFpsRanges|availableHighSpeedVideoConfigurations' -Context 0,8
  ```
  `dumpsys media.camera` 输出非常大，务必限流 `Select-Object -First N`，避免超长卡住。
- 本机普通预览会话 `aeAvailableTargetFpsRanges` 上限只有 30fps。
  60fps 只存在于 `availableHighSpeedVideoConfigurations`，需要 `createConstrainedHighSpeedCaptureSession`，
  且不能同时挂当前识别用的 YUV `ImageReader` 流，所以“预览 + 实时识别”链路最高就是 30fps。
- 切后台/锁屏后再次进入报相机错误 `3`（CAMERA_SERVICE）：
  - 在 `Activity.onPause` 主动停止 CameraController，`onResume` 自动重新打开；
  - 相机错误回调里加自动退避重试，而不是直接落到不可用页让用户返回重启。
- 设备能力（摄像头列表、FPS 范围）可通过 `CameraManager.getCameraCharacteristics(id)` 读取；
  设置界面按能力过滤选项，避免给出不可用档位。

## 5. 网络与系统权限

- 用 `HttpURLConnection` 解析短链跳转前，`AndroidManifest.xml` 必须声明：
  ```xml
  <uses-permission android:name="android.permission.INTERNET" />
  ```
  否则会抛 `SecurityException`（容易被静默 catch 成“打不开”）。
- 实测 `https://qm.qq.com/q/xxxx` 会 302 到 `https://qm.qq.com/cgi-bin/qm/qr?k=...`，
  从最终链接取 `k` 后构造手机 QQ 组件深链：
  ```
  mqqopensdkapi://bizAgent/qm/qr?url=http%3A%2F%2Fqm.qq.com%2Fcgi-bin%2Fqm%2Fqr%3Ffrom%3Dapp%26p%3Dandroid%26k%3D<k>
  ```
- 检查手机是否装了 QQ：
  ```powershell
  adb shell pm list packages | Select-String -Pattern 'tencent.mobileqq'
  ```

## 6. 常用命令速查

```powershell
adb devices -l
adb shell wm size
adb shell pidof wolf.astell.namecard
adb shell am force-stop wolf.astell.namecard
adb shell am start -n wolf.astell.namecard/.MainActivity
adb install -r <apk>
adb logcat -b crash -d -v time | Select-Object -Last 150
```
