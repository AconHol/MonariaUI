<div align="center">

# MonariaUI

*Less color. Pure aria.*

一个界面灵感源自**电子纸**、**灰阶液晶**与**段码点阵屏**的 Android 音乐播放器（Kotlin · Jetpack Compose）。  

[![Latest Release](https://img.shields.io/github/v/release/AconHol/MonariaUI?label=Release&style=flat-square)](https://github.com/AconHol/MonariaUI/releases/latest)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-222222?style=flat-square)](LICENSE)
[![Platform](https://img.shields.io/badge/Android-8.0%2B-333333?style=flat-square)](https://github.com/AconHol/MonariaUI/releases/latest)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-555555?style=flat-square)](#构建与目录)

<br/>

<img src="docs/screenshots/hero-themes.jpg" alt="Monaria 三套屏幕材质总览" width="100%" />

</div>

---

## 界面预览

### 三种屏幕材质

三套主题共用一套布局与组件，只切换「屏幕材质」、字体与刷新动效：

| A · 电子纸（E-Paper） | C · 灰阶液晶（Gray LCD） | D · 段码加点阵（Segment + Dots） |
| :---: | :---: | :---: |
| <img src="docs/screenshots/theme-a-epaper.jpg" alt="电子纸主题播放页" width="260" /> | <img src="docs/screenshots/theme-c-lcd.jpg" alt="灰阶液晶主题播放页" width="260" /> | <img src="docs/screenshots/theme-d-segment.jpg" alt="段码加点阵主题播放页" width="260" /> |
| 纸色底纹与宋体排版，支持无边框墨粒散落封面与快速墨线扫屏 | 4 级灰像素网格、条纹标题栏、液晶拖影与像素快捷键条 | 七段数码管、固定状态图标、频谱条与唯一的橙红高亮色 |

### 更多细节

<table>
  <tr>
    <td width="50%" align="center">
      <img src="docs/screenshots/feature-lyrics.jpg" alt="墨迹晕染歌词" width="100%" /><br/>
      <sub><b>墨迹歌词</b> — 歌词随播放逐字清晰，如墨渗入纸面</sub>
    </td>
    <td width="50%" align="center">
      <img src="docs/screenshots/feature-landscape.jpg" alt="灰阶液晶横屏终端模式" width="100%" /><br/>
      <sub><b>横屏终端</b> — 灰阶液晶横屏自动切换为分栏终端布局</sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="docs/screenshots/feature-segment.jpg" alt="段码屏与逐字高亮" width="100%" /><br/>
      <sub><b>段码屏 · 点阵</b> — 七段时钟与点阵频谱，仅保留正在唱的字的高亮色</sub>
    </td>
    <td width="50%" align="center">
      <img src="docs/screenshots/feature-tablet.jpg" alt="平板分栏布局" width="100%" /><br/>
      <sub><b>平板与大屏</b> — 左右分栏同时浏览歌单、播放控制与待播队列</sub>
    </td>
  </tr>
</table>

---

## 核心特性

- **完整界面与视觉效果**：内置电子纸、灰阶液晶、段码点阵三套屏幕风格，涵盖播放页、逐字歌词、歌词卡片、桌面歌词、桌面小组件、封面碎裂/墨点动效，适配横屏、平板与 Android TV（遥控器操作）。
- **听歌时长**：在本机记录每次播放，按周、月、年查看，三种屏幕分别画成打孔纸卷、音序器与电平表，可保存听歌小票或报告；记录可导出与恢复，不会上传。
- **音频输出**：支持 USB 解码器独占输出（默认关闭）与扬声器播放优化，音频设备断开时自动暂停。
- **纯本地音乐与数据**：扫描并播放本机音频文件，自带 APE、ALAC 与 AIFF 播放支持；下载的歌曲可导出到手机的公共音乐文件夹；歌单、喜欢的音乐、播放历史全部保存在本地，支持随时备份与恢复（备份文件格式通用）。
- **MusicFree 插件支持**：支持用户自行导入 MusicFree 插件作为扩展曲库（搜索、排行榜、推荐歌单、导入歌单等，取决于插件能力）。
- **洛雪自定义源支持**：支持导入洛雪自定义音源以解析播放地址与歌词（洛雪源本身不含曲库，需配合插件歌曲或带有平台标识的备份数据使用）。
- **纯净零内置**：应用**不内置、不分发**任何第三方曲库、插件或音源脚本，第三方脚本均运行在独立隔离进程中。

---

## 下载与安装

前往 [**Releases 页面**](https://github.com/AconHol/MonariaUI/releases/latest) 下载最新的 `Monaria-Local-*-live-release.apk` 安装即可：

- **系统要求**：Android 8.0（API 26）及以上
- **应用包名**：`ink.music.local`
- **检查更新**：应用每天最多访问一次 GitHub 查询最新的 Release，发现新版本时提供下载链接，由浏览器打开；应用本身不下载安装包。可在「设置 › 关于」中手动检查或关闭自动检查。

---

## 构建与目录

```text
android/                Android 工程（Kotlin、Jetpack Compose）
design/style-samples/   可交互的视觉样张（单文件 HTML，浏览器直接打开）
docs/architecture.md    架构图与各模块的内容
docs/design-spec.md     界面设计规范
docs/screenshots/       README 展示用效果图
```

使用内置脚本构建（需 JDK 17、Android SDK 与 NDK）：

```bash
bash android/gw :app:assembleLiveDebug      # 构建 Debug 包
bash android/gw :app:assembleLiveRelease    # 构建 Release 包（推荐日常使用，性能更好）
```

- 先把 `JAVA_HOME` 指向 JDK 17，`ANDROID_HOME` 指向 Android SDK。
- NDK 用 `sdkmanager "ndk;28.2.13676358"` 安装，APE 与 ALAC 的解码库和 USB 独占输出需要它。
- 使用 `android/gw` 时安装包生成在 `~/.cache/ink-music-build/<仓库目录名>/app/outputs/apk/`；直接运行 `gradlew` / `gradlew.bat`（如 Windows 下进入 `android` 目录运行 `gradlew.bat :app:assembleLiveRelease`）时生成在 `android/app/build/outputs/apk/`。两者均使用本机调试签名，不能覆盖安装 Releases 里的版本。

---

## 许可与声明

- 本项目源码采用 **[GNU General Public License v3.0 (GPL-3.0)](LICENSE)** 开源协议发布。
- 自定义音源与 MusicFree 插件接口、脚本运行环境及第三方库说明请参阅 [NOTICE](NOTICE) 与 [android/data/lx/NOTICE.md](android/data/lx/NOTICE.md)。
- 字体文件沿用各自对应的开源字体许可（如 SIL OFL 1.1），详见 `android/ui/theme/licenses/` 与 `android/ui/theme/FONTS.md`。
