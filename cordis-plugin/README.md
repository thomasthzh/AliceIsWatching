# AliceIsWatching 多端守护扩展 (`alice-watching`) v2.1.0

面向 AL-1S Cordis Marketplace 的 **AliceIsWatching v2.1** 官方沙盒扩展包（与 `alice-is-watching/cordis-plugin` 逐字节镜像同步）。

## 架构与原生视觉特性

- **单网关边界**：宿主机由跨平台 Go Host v2.0（`127.0.0.1:47821`）唯一持有网关与 `~/.alice-watching/` 身份库，本外部扩展绝不启动第二网关，也不访问文件系统或子进程。
- **内置自动退让与三轴诚实状态**：当 `THZH-Alice` 官方内置 10 号插件 `watching` 已启用时，本扩展自动感知 `ctx.watching` 并优雅退让；严禁在离线/待机态硬编码 `tone: 'ok'` 伪绿灯。
- **同源声明式 `artId` 与三镜像同哈希**：随包提供纯静态白名单 `art-assets.mjs`（与内置插件及主仓 `cordis-plugin/` 三镜像 SHA-256 100% 一致），扩展仅向上游传递声明式 `artId`，供宿主经 `createElementNS` 安全建树。
- **全 7 关供应链安全**：零 Node 内置模块导入、零 `process.*` / `eval` / 动态 `import()` / `.innerHTML`，HTTP 路由严格限定在 `/__alice/ext/alice-watching/*`，卸载后零句柄残留。

## 权限与能力

- `ui:card`
- `ui:status-pill`
- `ui:command`
- `http:route`（仅 `/__alice/ext/alice-watching/status`）

## 安装

默认禁用（需在 Armory 面板手动启用）：将本目录复制到 `~/.thzh-alice/plugins/alice-watching/` 后重新扫描外部插件。
