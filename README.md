# Renako

全平台、本地优先的 CRDT 记笔记软件，支持 **Windows**、**Linux (Wayland / X11)** 与 **Android（手机 / 平板）**。

## 核心特性

- **笺纸 (Folio, `.md`)**：Obsidian 风格流式编辑，支持交互式待办复选框、GFM 表格、Callout 提示框、双向链接 `[[...]]`、LaTeX 数学公式、Mermaid 流程图/时序图/饼图，以及兼容 `obsidian-graphs` 语法的交互式函数图像绘制（含滑块实时调参、缩放平移）。
- **绘板 (Canvas, `.excalidraw`)**：兼容 Excalidraw v2 的无限手绘白板，支持插入并批注 PDF 页面。
- **算表 (Grid, `.grid` / `.csv`)**：Excel 风格电子表格，内置 25+ 常用公式实时求值。
- **无感多端同步**：结构化笔记全部通过 **Automerge CRDT** 无冲突合并；PDF、图片等二进制资源严格采用 **SHA-256 内容寻址 (CAS)** 独立存储，不塞入 CRDT。支持 S3 兼容存储 / WebDAV / 本地目录，编辑后增量推送、后台静默拉取热合并、断网离线自愈。
- **Mochi UI**：基于 [mochi-compose](https://github.com/feice11/mochi-compose) 构建，自绘桌面标题栏，支持默认 / 跟随系统（Linux XDG Portal / GTK / KDE Qt / Windows / Android）/ 自定义主题色、UI 与内容字体切换、自适应桌面/平板/移动端布局，以及内置 GitHub Releases 更新检测。

## 本地构建

```bash
# 运行核心单元测试
./gradlew :renako-core:test

# 构建 Linux 桌面端可执行程序与 DEB 包
./gradlew :app-desktop:createDistributable :app-desktop:packageDeb

# 运行桌面端
./app-desktop/build/compose/binaries/main/app/Renako/bin/Renako
```

## 多平台发版产物

每次推送 `v*` 标签后，GitHub Actions 自动构建并发布：
- **Linux**：`.deb`、`.rpm`、`.AppImage`、`.flatpak`
- **Windows**：`.msi` 安装包与便携版 `.zip`
- **Android**：`.apk`
