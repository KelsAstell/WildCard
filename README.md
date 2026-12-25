<p align="center">
  <img src="logo.png" width="128" alt="WildCard Logo" />
</p>

<h1 align="center">WildCard · 斯宝名片</h1>

<p align="center">
  <strong>为兽圈扩列 / 漫展社交准备的 Android 名片扫描与友人管理工具</strong>
</p>

<p align="center">
  <a href="https://github.com/KelsAstell/WildCard/stargazers"><img src="https://img.shields.io/github/stars/KelsAstell/WildCard?style=flat-square&amp;logo=github" alt="GitHub stars" /></a>
  <a href="https://github.com/KelsAstell/WildCard/forks"><img src="https://img.shields.io/github/forks/KelsAstell/WildCard?style=flat-square&amp;logo=github" alt="GitHub forks" /></a>
  <a href="https://github.com/KelsAstell/WildCard/issues"><img src="https://img.shields.io/github/issues/KelsAstell/WildCard?style=flat-square&amp;logo=github" alt="GitHub issues" /></a>
  <a href="https://github.com/KelsAstell/WildCard/commits/main"><img src="https://img.shields.io/github/last-commit/KelsAstell/WildCard?style=flat-square&amp;logo=git" alt="Last commit" /></a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&amp;logo=android&amp;logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-2.0.21-7F52FF?style=flat-square&amp;logo=kotlin&amp;logoColor=white" alt="Kotlin 2.0.21" />
  <img src="https://img.shields.io/badge/OpenCV-4.12.0-5C3EE8?style=flat-square&amp;logo=opencv&amp;logoColor=white" alt="OpenCV 4.12.0" />
  <img src="https://img.shields.io/badge/ZXing-3.5.3-333333?style=flat-square" alt="ZXing 3.5.3" />
</p>

<p align="center">
  <a href="https://github.com/KelsAstell/WildCard/releases/latest"><img src="https://img.shields.io/github/v/release/KelsAstell/WildCard?style=flat-square&amp;logo=github&amp;label=release" alt="Latest release" /></a>
  <a href="https://github.com/KelsAstell/WildCard/releases/latest/download/WildCard-v1.3-release.apk"><img src="https://img.shields.io/badge/Download-APK-2F6FEB?style=flat-square&amp;logo=android&amp;logoColor=white" alt="Download APK" /></a>
</p>

## 为什么艾斯要做这个？

事情其实很简单：艾斯去了一趟兽聚，交换了一堆名片，回家以后突然发现——**该怎么整理这些东西？**

一张张翻相册、去重核对、扫所有的二维码、对昵称、回忆这张卡到底是在哪场活动收到的...我已急哭
想找个顺手的工具，结果全网都没找到特别合适的...既然如此，那就自己搓一个好了。

于是有了 **WildCard（应用名：斯宝名片）**。

它最初只是一个「兽聚回来急着用」的小工具，后来越做越复杂：**从扫描名片、识别二维码、一键跳转各平台，到联系人归档、扩列时间线，再到可以在电脑上操作的 WebUI**。做着做着，已经不太像最初那个临时小工具了。

如果你也有一叠不知道有没有重复的、又不知道怎么整理的友人名片，希望它能帮上忙。
祝大家扩列愉快，线下见面都能顺利认出彼此！

## 它能做什么？

- **扫描名片**：拍照或从相册导入，自动识别名片边缘，透视拉正并增强画面。
- **识别二维码**：提取卡片上的社交平台链接，自动分类成可以点击的联系方式。
- **整理联系人**：把同一个人的多版名片/多个平台信息归到一起，避免联系人越攒越乱。
- **记录友人时间线**：记录什么时候收到名片、什么时候成为好友，也可以添加纪念日和图片。
- **电脑上管理**：手机开启局域网 WebUI 后，就能在电脑浏览器里批量查看和编辑。
- **本地保存与备份**：资料保存在手机本地，可以打包导出，也能在需要时导入。

## 界面预览

| 首页 | 侧边菜单 | 所有名片 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home.jpg" width="240" alt="首页" /> | <img src="docs/screenshots/drawer.jpg" width="240" alt="侧边菜单" /> | <img src="docs/screenshots/allcards.jpg" width="240" alt="所有名片" /> |

| 名片详情 | 联系人 | 联系人时间线 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/viewer.jpg" width="240" alt="名片详情" /> | <img src="docs/screenshots/contacts.jpg" width="240" alt="联系人" /> | <img src="docs/screenshots/contact_detail.jpg" width="240" alt="联系人时间线" /> |

| WebUI 手机端 | 导入 / 导出 | 设置 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/webui.jpg" width="240" alt="WebUI 手机端" /> | <img src="docs/screenshots/transfer.jpg" width="240" alt="导入导出" /> | <img src="docs/screenshots/settings.jpg" width="240" alt="设置" /> |

### 电脑端 WebUI

<p align="center">
  <img src="docs/screenshots/webui_desktop.png" width="760" alt="电脑端 WebUI" />
</p>

## 功能特性

### 扫描与识别

- 相机实时取景，自动检测名片四边并框选；支持正面 / 反面分次扫描
- 基于 OpenCV 的透视拉正与画质增强，增强强度可调；确认页支持旋转 90°、切换原图 / 增强对比、手动微调四角
- 支持从相册导入名片图片，支持拍照补光；识别到与已建档名片相同的二维码时会提示重复
- 使用 ZXing 识别名片上的二维码，自动清理跟踪参数并归类：QQ、微信、QQ 音乐、腾讯文档、哔哩哔哩、小红书、微博、抖音、淘宝、京东、网易云音乐、支付宝、钉钉、知乎、GitHub 等
- 识别出的链接可在确认页手动修改；QQ 群链接、QQ 机器人名片等可解析为对应 App 的深链直接打开

### 名片与联系人管理

- 首页展示收录名片数、联系信息数、展会数、最近收录时间与最近名片，附兽聚倒计时入口
- 所有名片页支持按昵称、状态、展会、联系信息搜索（支持 `*` `?` 通配符），高级筛选支持日期范围、展会多选、状态标签多选
- 名片详情页可查看正反面、保存图片、修改扩列状态、跳转联系方式，并在同一联系人的多张名片间切换
- 同一联系人的多版名片会自动聚合，联系方式去重，扩列状态与「扩列成为好友」日期挂在联系人下共享
- 联系人时间线串联「收到第 N 版名片」「扩列成为好友」「自定义纪念日」「纪念图片」等节点，可调整节点日期，并一键生成分享时间线长图
- 支持自定义扩列状态标签与常用展会标签

### 局域网 WebUI

- 手机端内置纯 Java Socket 实现的 HTTP 服务，电脑浏览器访问即可查看、新建和编辑联系人、名片与时间线纪念节点
- 支持访问密码鉴权（`Authorization: Bearer` 或 `X-Access-Password`），可选择仅监听当前局域网 IP 或监听 `0.0.0.0`
- 内置接口文档页面 `/docs`，包含联系人 / 名片 / 纪念节点接口说明与 curl 示例
- 默认端口 `8765`，仅在 App 进程运行期间可用

### 数据与外观

- 全部数据（名片图片、联系人、时间线纪念图片）保存在应用私有目录，不依赖云端服务
- 支持将全部联系人、名片正反面、联系方式、扩列状态与日期、纪念日、纪念图片打包为一个 ZIP 备份文件；导入时按 ID 合并，不删除现有数据
- 多种昼夜主题：天使蓝、恶魔绿、PCD 灰、跟随系统，搭配手绘涂鸦风格背景
- 相机设置支持前后摄像头切换、480P / 720P / 1080P / 2K 画面大小、画质档位、15 / 30 FPS 目标帧率与画质预览

## 快速开始

### 下载安装

不想自己编译，可以直接下载最新 Release APK：

[WildCard-v1.3-release.apk](https://github.com/KelsAstell/WildCard/releases/latest/download/WildCard-v1.3-release.apk) · [查看全部 Releases](https://github.com/KelsAstell/WildCard/releases)

### 环境要求

| 项目 | 版本 |
| --- | --- |
| Android | 8.0（API 26）及以上，arm64-v8a 设备 |
| JDK | 17 及以上 |
| Android SDK | compileSdk / targetSdk 35 |
| Gradle | 8.11.1 |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.0.21 |

### 构建与运行

推荐直接用 Android Studio 打开 `android` 目录，等待 Gradle 同步完成后运行 `app` 配置。

命令行构建需要本机安装 Gradle 8.11.1 与 JDK 17+：

```bash
cd android
gradle :app:assembleDebug
```

生成的 APK 位于 `android/app/build/outputs/apk/debug/app-debug.apk`，安装到设备：

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

> 仓库中的 `gradle-wrapper.properties` 指向本地 Gradle 分发包。如果直接执行 `./gradlew` 或 `.\gradlew.bat` 失败，请改用 Android Studio，或使用本机 Gradle 8.11.1 构建。

### 使用流程

1. 首页点击右下角扫描按钮，对准名片正面自动框选，点击快门拍摄；也可以点「相册」导入已有图片
2. 在确认页查看拉正与画质增强效果，必要时旋转或手动调整四角，确认二维码解析出的联系方式，点击「确认建档」
3. 如需记录背面，可继续扫描背面
4. 填写昵称、收到名片的展会，选择归入已有联系人或新建联系人后保存
5. 在「联系人」中查看汇总后的联系方式与时间线，添加纪念日 / 纪念图片，或生成分享时间线图片
6. 需要电脑端编辑时，从左侧抽屉进入「WebUI」，设置访问密码并启用；同一局域网内访问 `http://<手机IP>:8765` 即可（接口文档：`http://<手机IP>:8765/docs`）

## 技术栈

- **语言与 UI**：Kotlin，原生 View 与自绘组件（未使用 Compose）
- **相机**：Android Camera2 API，支持实时预览、自动对焦、补光灯与前后摄切换
- **图像处理**：OpenCV 4.12.0 Android SDK，负责边缘检测、轮廓拟合、透视变换与画质增强
- **二维码**：ZXing core 3.5.3，支持多尺度与分块识别
- **WebUI**：纯 Java `ServerSocket` HTTP 服务 + 原生 HTML / CSS / JS 静态页面（`assets/webui`）
- **数据存储**：应用私有目录下的 JSON 索引与 JPEG 图片，SharedPreferences 保存设置
- **备份**：ZIP（`backup.json` + 图片文件）
- **构建**：Gradle 8.11.1 / AGP 8.7.3 / Kotlin 2.0.21 / JDK 17

## 项目结构

```text
WildCard/
├── android/                              Android 工程
│   └── app/src/main/
│       ├── java/wolf/astell/namecard/
│       │   ├── MainActivity.kt           页面路由、状态管理与系统交互
│       │   ├── HomeScreen.kt             首页
│       │   ├── ScannerScreen.kt          扫描取景页（Camera2 + 实时检测）
│       │   ├── CameraController.kt       相机控制
│       │   ├── ReviewScreen.kt           确认页（增强、旋转、四角微调、二维码）
│       │   ├── CardDetector.kt / Vision.kt  名片边缘检测与 OpenCV 图像处理
│       │   ├── QrLinks.kt / LinkIndex.kt 二维码识别、链接清理、分类与 App 跳转
│       │   ├── AllCardsScreen.kt         所有名片（搜索与高级筛选）
│       │   ├── CardViewerOverlay.kt / CardEditOverlay.kt  名片详情与编辑
│       │   ├── ContactsScreen.kt         联系人列表
│       │   ├── ContactDetailOverlay.kt   联系人详情与时间线
│       │   ├── ContactTimeline.kt        时间线节点聚合
│       │   ├── TimelineShareRenderer.kt  时间线分享长图渲染
│       │   ├── CardStore.kt              名片、联系人、纪念节点与图片存储
│       │   ├── ContactBackup.kt          ZIP 备份导出与合并导入
│       │   ├── WebUiServer.kt            局域网 WebUI 服务与 REST API
│       │   ├── WebUiScreen.kt / WebUiConfig.kt  WebUI 配置页与配置存储
│       │   ├── Settings.kt / SettingsScreen.kt 相机、主题等设置
│       │   ├── SideDrawer.kt             侧滑菜单
│       │   └── Ui.kt / DoodleBackgroundDrawable.kt  主题与通用 UI 组件
│       ├── assets/webui/                 内置 WebUI 静态页面与接口文档
│       └── res/                          应用图标、主题与资源
├── docs/screenshots/                     README 界面截图
├── logo.png                              应用图标
└── ADB.md                                本机调试与 Camera2 经验笔记
```

## 权限与隐私

应用仅申请以下权限：

| 权限 | 用途 |
| --- | --- |
| `CAMERA` | 扫描名片时使用相机取景与拍照 |
| `INTERNET` | 启用局域网 WebUI，以及解析 QQ 等短链接跳转 |

所有名片图片、联系人与时间线数据均保存在设备本地应用私有目录中，不上传到任何服务器。WebUI 默认只监听当前局域网 IP，并需要访问密码；如果将监听范围改为 `0.0.0.0`，请先备份数据并设置足够复杂的密码。

## 开发与调试

- 应用包名：`wolf.astell.namecard`，入口 Activity：`wolf.astell.namecard/.MainActivity`
- 本机 Android 调试与 Camera2 踩坑记录见 [ADB.md](ADB.md)

README 中的界面截图均取自实机，可通过无线调试（ADB over Wi-Fi）截取：

```bash
adb connect <手机IP>:<无线调试端口>
adb shell screencap -p /sdcard/shot.png
adb pull /sdcard/shot.png docs/screenshots/shot.png
```

## 许可证

本项目采用 [MIT License](LICENSE) 开源。你可以自由地使用、修改和分发本项目的代码（包括商业用途），只需在副本或实质性部分中保留原始版权声明与 MIT 许可证副本。

项目使用的 OpenCV（Apache-2.0）、ZXing（Apache-2.0）等第三方组件遵循各自的开源许可证。

## Star History

<a href="https://www.star-history.com/?repos=KelsAstell%2FWildCard&amp;type=date&amp;legend=top-left">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=KelsAstell/WildCard&amp;type=Date&amp;legend=top-left&amp;theme=dark" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=KelsAstell/WildCard&amp;type=Date&amp;legend=top-left" />
    <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=KelsAstell/WildCard&amp;type=Date&amp;legend=top-left" width="100%" />
  </picture>
</a>

---

<p align="center">Made by 大以巴狼艾斯</p>
