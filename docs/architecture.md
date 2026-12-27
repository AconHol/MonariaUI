# 架构

Monaria Local 没有服务器，也没有账号：全部代码和数据都在手机里。应用内部分成界面层和数据层，中间只有一组接口。

```
┌──── 手机上的 Monaria Local（一个 APK） ──────────────────────┐
│                                                              │
│  app             入口、桌面歌词、小组件、壁纸联动、依赖注入  │
│                                                              │
│ 【界面层】                                                   │
│  ui:screens      各个页面、播放页、设置、英文文案            │
│  ui:theme        三种屏幕的外观、刷新与墨迹效果              │
│       │                                                      │
│       ▼  只认接口，不知道数据从哪来                          │
│   ┌──────────────────────────────────────────────────────┐   │
│   │ core:contract  接口：曲库、搜索、歌词、播放、下载等  │   │
│   │ core:model     数据类型：歌曲、歌词、设置；歌词解析  │   │
│   └──────────────────────────────────────────────────────┘   │
│       ▲  实现这些接口                                        │
│       │                                                      │
│ 【数据层】                                                   │
│  data:repo       本地歌曲与标签、歌单、播放历史、设置、备份  │
│  data:cloud      MusicFree 插件曲库                          │
│  data:lx         音源脚本与插件的运行环境（单独进程）        │
│  data:download   下载                                        │
│  playback        播放引擎、通知栏、播放来源                  │
│                                                              │
└──────────────────────────────────────────────────────────────┘
        │  网络请求
        ▼
  LRCLIB 歌词站、用户导入的插件和音源所访问的网址
```

| 模块（`android/` 下） | 层 | 内容 | 依赖的本工程模块 |
|---|---|---|---|
| `app` | 入口 | Activity、桌面歌词、小组件、壁纸联动；`src/live` 与 `src/fake` 决定接口由谁实现 | `ui:screens`、`core:contract`；live 另加 `data:repo`、`data:download`、`playback`，fake 另加 `core:testing` |
| `ui/screens` | 界面 | 全部页面、播放页、导航、设置、更新日志、英文文案 | `ui:theme`、`core:contract` |
| `ui/theme` | 界面 | 三种屏幕的主题、字体、文字遮罩、刷新效果 | `core:model` |
| `core/contract` | 共享 | 接口 | `core:model` |
| `core/model` | 共享 | 数据类、歌词解析 | 无（纯 Kotlin） |
| `core/testing` | 样例 | 全部接口的样例实现，供 fake 版和测试使用 | `core:contract` |
| `data/repo` | 数据 | 本地歌曲与标签、歌单与喜欢、Room 缓存、DataStore、歌词来源、版本匹配、备份、检查更新 | `core:contract`、`data:cloud`、`data:lx` |
| `data/cloud` | 数据 | 把 MusicFree 插件接成曲库 | `core:model` |
| `data/lx` | 数据 | 洛雪脚本和 MusicFree 插件的运行环境，在单独的进程 `:lx` 里 | `core:contract` |
| `data/download` | 数据 | WorkManager 下载 | `core:contract`、`data:repo` |
| `playback` | 数据 | Media3 播放服务、音频缓存、音频焦点、通知栏、播放来源 | `core:contract`、`data:repo` |

- 界面层不引用数据层的任何模块，因此 fake 版可以用同一套界面接样例数据，不联网也能查看所有页面。
- 改数据类型或接口时，`core/model` 或 `core/contract`、数据层的实现、`core/testing` 的样例要一起改。
- 应用自带的网络访问只有 LRCLIB 歌词匹配，其余请求都由用户导入的插件和音源决定。
