# Monaria 本地版发布指南

源码在 /mnt/Storage1/projects/ink-music-local（分支 `local`），完整版在 /mnt/Storage1/projects/ink-music（分支 `main`）。在 Linux 构建机执行。先确认 Windows 主机在线且 /mnt/Storage1 已挂载为 CIFS。共享盘不可写时停止，不改用临时目录发布。

## 从 main 同步

main 每次更新后，除账号管理以外的改动都合入这个分支。

```bash
bash tools/local/sync-main.sh
```

脚本要求工作树干净，然后合并 main 且不提交：这里已删除的文件保持删除；L10n.kt 和 Changelog.kt 取 main 的内容再裁剪；README、AGENTS、NOTICE 和本文保留本分支的版本。剩下的冲突会列出来，处理原则：

- 与界面、播放、歌词、下载、音源有关的改动照收。
- 与登录、账号、平台接口有关的改动不收。对应的界面若由 `Feature` 控制，保留代码即可，它在这里不会显示。
- 新的功能开关 `Feature` 不要加到 `LxScript.catalogFeatures` 以外的地方。

处理并 `git add` 后运行 `bash tools/local/sync-main.sh --check`，通过后跑完整测试，再 `git commit` 完成合并。只有这个分支才有的文案写在 L10nLocal.kt。

## 验收

```bash
git diff --check
bash tools/local/guard.sh
bash android/gw test :app:assembleLiveDebug :app:assembleFakeDebug
bash android/gw --stop
```

只从仓库根目录通过 android/gw 串行构建。错误先找首条编译错误或失败的测试，报告在 ~/.cache/ink-music-build/ink-music-local/ 下。退出码 137 时先停止 Gradle，确认没有并行构建和内存压力。不要放宽阈值或跳过失败项。

## 构建和交付

版本号与 main 一致，不单独递增。

```bash
bash tools/release.sh 0.28.4
```

脚本检查版本和平台代码，运行全量测试并构建两个 debug 包，再构建两个 release 包。校验 live 包名 ink.music.local、fake 包名 ink.music.local.fake、版本号、版本代码与签名。证书 SHA-256 必须等于
`28f7d06b43592fbd29970506a71eca3670a10932916efbbc9d176dd47854a84c`。证书不匹配时核对主机和外部签名配置，禁止更换签名绕过检查。

下列路径均相对于 /mnt/Storage1/outputs/ink-music-local，v 替换为实际版本。完整版的安装包在另一个目录，两者互不覆盖。

- apk/v/Monaria-Local-v-live-release.apk
- apk/v/Monaria-Local-v-fake-release.apk
- monaria-local-live-release.apk
- monaria-local-fake-release.apk

公开发布源码时注意：这个分支的 Git 历史里仍有完整版的登录和平台接口代码。只公开当前文件的快照，不要推送历史。

## Waydroid 验收

共享设备通过 ssh arch 访问。只操作 ink.music.local 和 ink.music.local.fake，不要改动完整版 ink.music 的数据。安装约十分钟，SwiftShader 无 GPU。平板尺寸用 `wm size 1920x1200`、`wm density 240`。

```bash
bash tools/waydroid/wd.sh install /mnt/Storage1/outputs/ink-music-local/monaria-local-live-release.apk
bash tools/waydroid/wd.sh sh 'am start -n ink.music.local/ink.music.MainActivity'
PKG=ink.music.local bash tools/waydroid/wt.sh top
PKG=ink.music.local bash tools/waydroid/wt.sh shot /mnt/Storage1/outputs/ink-music-local/screens/check.png
```

每次输入前确认前台是目标包。先看截图确认坐标，禁止点应用外或从根页返回。桌面歌词约在 y=215–292，不能移动或关闭。禁止停用其他应用、关闭安装验证、修改 SYSTEM_ALERT_WINDOW 或接触 promo.txt。设备临时文件只能在 /data/local/tmp 下以 cz_ 开头，使用后删除。结束时清理本次导入的音源和歌单，暂停播放，恢复 wm size 900x1800、wm density 320，动画倍率均为 1。
