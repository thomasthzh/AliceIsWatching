<img src="android/res/drawable-nodpi/alice.png" width="96" alt="AliceIsWatching">

# 爱丽丝在看着你 · AliceIsWatching 1.0

**在 Android 上接着读 Windows 里的 Codex、Antigravity 和 DSH Go。** 选择允许接入的会话后，通过自己的 Tailscale 网络使用。没有云端中继，不需要把对话上传到仓库。

Android 8.0+ 原生应用 · Windows x64 本机网关 · Tailscale 私网

![Android 15 原生界面测试渲染，内容为演示数据](AliceIsWatching.png)

## 先试四个场景

1. **找回旧答案**：会话页选来源，点「搜索 → 查正文」。查的是电脑已选的会话，不止标题和当前一页。点结果回到原消息，返回仍保留结果。可以按来源筛选，逐文件从新到旧分页，每批最多 16 条命中；单次界面最多保留 160 条。每条最多检索 256 KiB 可见正文，超过首屏节选的命中单独显示匹配段落。不建持久化全文索引。
2. **断网继续读**：已配对后，打开会话的「••• → 保存本页供离线阅读」，回会话页点「离线」。按需加密收藏最多 3 条会话，每条保留当前位置附近最多 32 条消息节选。收藏不自动更新，离线页只可读、搜索和起草，不含 Git、审批和执行权限。移除收藏不影响草稿、电脑原文或其他会话。
3. **检查连接**：「连接」显示最近一次同步时间和网关请求耗时，包含网络及电脑处理时间，不是帧率或纯网络时延。可随时手工刷新。
4. **避免重复操作**：发送、审批、中断和撤回前先记下对应请求的标识。回包丢失只核对状态，不自动重复提交，过期请求不会替代新的审批。

仓库包含源码、图标和演示截图。若使用完整发行压缩包，可直接运行下文的 `dist` 文件。克隆源码请按文末步骤构建。

## 电脑放下，手机接着读

桌面和手机共用所选会话的原始记录，不把三种 Agent 改造成同一种聊天室。会话标题来自近期提问，可能随对话更新。认线程请看项目和编号：Codex、Antigravity 有原始编号时显示首 8 位和末 4 位；“本地”编号是本应用的短标识，不是服务商的会话 ID。

| 在 Windows 网关窗口输入 | 手机上发生的事 |
|---|---|
| `H` 回车 | 电脑列出会话序号、项目、来源、短编号和标题，不改变手机位置 |
| `H 1` | 会话页出现「电脑交接」，点开定位到第 1 条会话最近的一问 |
| `H 1 2` | 定位到同一会话倒数第 2 问。可指定倒数 1–128 问，在近期范围内查找 |
| `H 0` | 取消当前交接，不清除手机已保存的阅读位置 |

一次只保留一个桌面交接，15 分钟有效。它是明确指定的提问，不会读取其他应用的当前窗口或滚动条。手机正在阅读时不强制切页。未连接电脑时，也可在演示首页点「电脑交接」体验。

![合成数据：审批和交接、定位第 24 轮、重新创建页面后恢复第 26 轮和草稿](Continuity.png)

- **先看需要你处理的事**：审批卡显示项目、命令摘要和剩余时间，点卡片查看完整请求，点「待处理」只看审批、回执待核对、需检查或等领取的任务。演示审批不执行命令。已过期审批不会继续接受决定。
- **按位置续读**：回到会话页点「继续阅读」，或直接点原会话。离开时记住首条可见消息及其纵向偏移；重新打开先核对文件身份、消息位置和内容。历史后面还有消息时，翻到页尾点「继续往下读」，也可点「最新」。看过末尾后，列表中的圆点表示末条消息有变化，不是精确未读数。
- **断线不重复发送**：原线程发送或排队前，先在手机保存本次发送编号和原文。网络中断后，网关接收结果不确定时显示「核对」，重连查回执，不自动重发。只清除已确认且仍与发送内容一致的草稿。已经另写新草稿时，查不到回执可先复制原文，手工核对后也可从「••• → 取回上次未确认的原文」找回上一条。回执只代表网关收下，不代表 Agent 已执行。独立项目提问不走这套回执。
- **换手机、解除配对或网关重启**：网关重启会丢失待发队列、任务状态、回执和配对。原手机请用「连接 → 同一电脑重新配对 · 保留草稿」，确认原 HTTPS 地址和电脑，输入新码；只恢复身份仍匹配的记录。请先核对未确认的发送。换电脑或明确选择「解除本机配对」会清除本机的配对与相关草稿、位置和待核对信息，不会跨设备同步。

## 先试阅读和切换

安装 `dist/AliceIsWatching.apk`，未配对时默认使用本地演示。前三条演示会话分别是 Codex、Antigravity 和 DSH Go。三种界面均为 Android View 自行实现，图中是测试渲染，不是远程桌面画面。

- **Codex**：折叠查看工具轨迹。点回复下方的「审查」区分已暂存和未暂存改动，点文件查看带行号的红绿差异。审查显示当前仓库的工作区，不推定是这轮 Agent 所改。点右上分栏图标重新读取。底部展示历史模型、推理强度（日志含这些字段时）与实际配置的权限；这是历史标签，不是切换模型。
- **Antigravity**：右上分栏打开总览。点回复后的成果卡全屏阅读，长按选文选「评注」可引用到草稿，或用底部「对这份成果补充要求」。未配置产物时不显示卡片。
- **DSH Go**：浅色对话流，点「轨迹」查看已加载事件并定位，点「文件」查项目。点「打开应用」启动手机上已安装的 DSH Go 正式版，原应用中自行选择电脑和会话。

- **点标题或项目名**：在同一个项目下切换会话。每条会话独立保存草稿，最近 5 条在进程内保留已读正文和展开状态。已配对时加密保存位置和草稿，重新启动后从电脑重读原文；演示草稿只保留在进程内。
- **点回复下方的转发箭头**：只把选中的一条回复追加到另一条会话的草稿。不会附加整段历史、替换原草稿或自动发送。长消息可从详情复制正文。
- **点「专注」**：收起输入区和工具栏，来新消息时不打断阅读。返回键退出专注模式。若本轮出现待审批命令，会恢复审批控件。
- **点输入区的阅读工具图标，再选「目录 / 上一问 / 查找 / Aa」**：跳到已加载的某次提问，搜索带高亮的消息，选择 15、17、19 或 22 sp 字号（首次使用按来源默认 16 或 17 sp）；代码默认换行，也可切成横向滑动。搜索计数以消息为单位，长消息按已载入的节选搜索。
- **点「•••」**：看当前会话能力、文件和 Git 差异，或转去原应用。文件页返回后恢复会话。Antigravity 的任务、计划、验收记录在会话末尾，按实际可读文件显示。

## 连接 Windows

1. 解压完整包，在可写目录运行 `dist/AliceIsWatchingHost.exe`。初次启动选取项目根目录、允许显示的具体 JSONL 或 DSH 压缩文件，再逐项选择交互权限。无须管理员权限。配置写到 EXE 同目录的 `projects.json`。也可将自备配置拖到 EXE 上打开。
2. **从折光 0.1–0.4 升级**：先保存旧版还没发出的文字，退出旧网关。覆盖安装同签名 APK，把自己的 `projects.json` 留在新版 EXE 旁；使用 Hook 时注意 EXE 路径。两端一起更新到 1.0，再从「连接」选择同一电脑重新配对。旧配置未开通的交互仍需在电脑上开启。
3. 让电脑、安卓手机同时连接自己的 Tailscale。先看 `tailscale serve status`，确认端口 8443 空闲；另开 PowerShell 窗口运行：

```powershell
tailscale serve --https=8443 http://127.0.0.1:47821
```

4. 保留两个窗口，电脑保持唤醒。手机「连接」页填上一步打印的 HTTPS 根地址，含端口，再输入电脑显示的 12 位一次性码。无需公网转发。首次使用可能要在 Tailscale 开启 HTTPS。建议只允许自己的设备访问该端口。
5. 核对手机显示的项目、会话和能力，切到蜂窝网络试一次。网关按 **P 回车**作废旧连接并生成新码；**Q 回车**退出，转发窗口按 **Ctrl+C** 停止。单机配对，配对码有效期 10 分钟、最多 8 次尝试。重新配对不撤销已提交的任务；要取消待发消息请先在原会话点「撤回」。

## 让不同 Agent 保留自己的能力

| 入口 | 本应用内可做 | 需要回到原应用 |
|---|---|---|
| Codex | 查看历史、工具摘要、续接已选持久线程；查看手机发起轮次的计划（若有）、申请中断、处理受支持的一次性命令审批 | 桌面正在执行的另一轮、文件越界审批、网络权限、复杂提问或其他未实现的交互 |
| Antigravity | 阅读所选会话和产物；向正在运行的指定会话排队补充要求，领取前可撤回 | 唤醒空闲的 App 会话、操作 IDE、审批或修改产物 |
| DSH Go | 阅读指定的 DeepSeek Harness 会话、查看工具调用名和已载入的轨迹，复制草稿 | 在 DSH Go 内选择相应远程主机、发送、审批及执行 |
| 项目 | 预览 Git 已跟踪的 UTF-8 文件、暂存及未暂存差异、打开配置的 HTTPS 项目预览 | 直接编辑文件、提交、终端及桌面操作 |

**来源**：Codex 常见位置为 `%USERPROFILE%\.codex\sessions\年\月\日\rollout-*.jsonl`。Antigravity App 为 `%USERPROFILE%\.gemini\antigravity\brain\会话UUID\.system_generated\logs\transcript.jsonl`，CLI 和 IDE 数据目录常为 `antigravity-cli` 和 `antigravity-ide`。按住 Ctrl 可在同一目录多选；新会话需补充到配置。网关不自动遍历其他私人会话，不接管桌面凭据。

修改配置前先退出网关。以下为一个配置示例，替换项目和文件路径后使用：

```json
[
  {
    "Name": "我的项目",
    "Root": "D:/Projects/MyApp",
    "Logs": [],
    "Review": false,
    "CodexMode": "read-only",
    "AntigravityHook": false,
    "Artifacts": false,
    "SessionLinks": {},
    "Preview": ""
  }
]
```

- `Logs`：所选 JSONL 的绝对路径数组。一个可交互的会话 ID 只在一个项目中登记。项目文件功能要求 Git 仓库根目录。
- `SessionLinks`：可选对象，键为完整会话 UUID，值为你从原应用取得的 HTTPS 会话地址。只接受与 Agent 对应的 `chatgpt.com` 或 `antigravity.google.com` 的路径链接，不接收参数、片段和登录凭据。不猜测链接，不保证原应用支持每个会话直达。未绑定时只能打开 ChatGPT 应用、Antigravity 官方控制台或已安装的 RustDesk，再手动选择主机和会话。
- `Review: true` 允许从项目页发起一次独立的 Codex CLI 临时只读提问，与原线程无关；最长 4 分钟。只保留最近一次结果。模型请求会使用电脑上的账号和额度，按该服务的设置传输上下文。

### Codex：在原线程开始新一轮

`CodexMode` 留空只读历史；`read-only` 在原线程内以只读沙箱分析；`workspace-write` 可修改项目文件，须在电脑配置中手动启用。后两者都会写入原会话历史。需要可从 PATH 启动且已登录的 Codex CLI，协议按 0.177.4 核对。

发送前先确认电脑上同一线程已经空闲。网关新开本地 app-server，检查账号可见性、UUID、目录、原记录路径、近端轮次标记、文件版本及返回的权限设置。账号可见不等于账号独占；独立进程的 notLoaded 不代表桌面空闲。最近 4 MiB 记录中若未找到明确的轮次结束标记，暂停续接。手机上次任务的“已完成”不能证明当前桌面轮次已结束。手机发起的新轮次未必会实时出现在已经打开的桌面窗口。发送前有更新会要求先读最新消息，结果不确定时请先核对原记录，不自动重试。

每次最长 12 分钟。仅 `workspace-write` 模式下，本轮在项目根目录发起的普通命令审批可在手机查看命令和理由并决定一次；批准可能允许命令在沙箱外运行，不是每条命令都会询问。2 分钟未处理则拒绝。网络、终端输入、文件授权及持久策略更改不代批。「中断」请求不回滚已完成改动。

### Antigravity：按会话排队，独立阅读产物

- 设置 `Artifacts: true`，只读取所选会话目录中的 `task.md`、`implementation_plan.md` 和 `walkthrough.md`。常规文件上限 256 KiB，预览 96 KiB。
- 设置 `AntigravityHook: true` 后，还需本人在**单目录项目**的 `.agents/hooks.json` 中合并以下配置。保留其他条目，按实际 EXE 路径替换示例，优先选择无空格路径。按原应用提示启用该工作区 Hook，重新打开工作区后在电脑执行一次正常对话。

```json
{
  "alice-mobile": {
    "PreInvocation": [
      {
        "type": "command",
        "command": "D:/Tools/AliceIsWatching/dist/AliceIsWatchingHost.exe --antigravity-hook",
        "timeout": 4
      }
    ]
  }
}
```

- 网关启动后首次匹配之前显示「待接入」。匹配规则为 Hook 事件、单一项目路径、会话 UUID、日志路径；提供了根会话 ID 时还要求一致。消息只保存在网关内存，10 分钟过期。扩展在**下一次模型调用之前**领取一次，不主动唤醒。交给 Hook 代表本机扩展已经输出，不代表模型已回复。失败或过期时点提示取回文本。关闭该功能可在原应用禁用这条 Hook，并将网关开关改为 false。
- 本机 Hook 使用当前 Windows 帐户缓存目录中的本地套接字，依赖系统支持。网关离线时扩展返回空对象。已有 App/IDE 会话不通过 ACP 创建替代会话。

### DSH Go：读取电脑上的 DeepSeek Harness 会话

从你的 DSH 工作区会话目录选择正在使用的 `session.vN.jsonl.zstd` 或 `session.vN.jsonl`（亦识别无版本号的名称），添加到 `Logs`，不必更改 DSH 存储设置。保留多代记录时选有效的最新一代。这里只取可识别的 user/message、assistant/message 文本和部分工具摘要，不读取模型推理、工具原始输出或登录信息。不是完整的 DSH 历史迁移或编辑回放。Zstandard 展开上限 64 MiB，最多在内存复用一个解压快照，原始日志不改写。移动端原应用入口按 [DSH Go](https://github.com/ccch1mneyyy/dsh-Go) 的 Android 正式包名启动，不显示虚假发送或自动接管状态。

## 实现与复测

- 手机使用 Android 原生 View，无 WebView。按字节游标反向读取，每页 32 条，单会话保留 320 条原始记录；工具摘要连续显示为一组。前台会话页约 1.3 秒、其他页面约 3.1 秒检查一次更新，ETag 未变返回 304；锚点仍在最新页时增量传输。不是后台推送或逐 token 直播。
- 只解析可识别的公开文本和部分已完成工具类别，不显示内部推理和原始工具输出。每次反向分页最多回扫 4 MiB；按位置向前读时按块跳过大型工具输出，单行大于 1 MiB 跳过。单条预览最多 12,000 字节，超出可按需读至 256 KiB。Git 列表最多展示前 240 个匹配项，文本与差异预览 96 KiB。隐藏路径和部分敏感文件名会过滤，但会话和文件正文可能仍含隐私。
- 网关只监听 `127.0.0.1:47821`，电脑授权重启失效；手机用 Android Keystore 与 AES-GCM 保护配对凭据、草稿、阅读位置和待核对记录。不会把整份会话或审批命令自动写入本机档案；手动引用到草稿的文字也会随草稿保存。输入停顿约 550 毫秒或切到后台时异步保存，突然断电可能丢失最后一次未完成的写入。不内置遥测或第三方中继。签名私钥不在交付包中。
- 复测包含普通与压缩的 DSH 合成事件、三套会话页和审查操作、合成 30,000 条记录、反向分页和增量、Git 差异、模拟 Codex 协议、Windows 网关及 Hook 子进程、Android 15 Robolectric 原生渲染（340 和 412 dp）、小屏字号与长代码定位。另测了加密离线收藏后重建页面、跨来源搜索、超长正文命中、操作确认隔离、30,000 条历史后追加 440 条、跨 4 MiB 工具输出续读、同大小同时间的来源变更、回执丢失时切换会话、首页 304 后正文补读、页面快速重建和 Windows 进程重新配对。
- **还需真机确认**：首次配对、Android Keystore 实际写入与进程回收、软键盘和系统栏、长文快速滚动帧率，以及 Tailscale 在 Wi-Fi / 蜂窝网络间切换。建议先用一个非关键项目，验证电脑交接、草稿恢复、手机发起的真实 Codex 轮次和 Antigravity 下一次调用，最后核对 DSH Go 原应用交接。未使用私人会话或真实模型做验收。

源码构建：Windows、Python 3.10+、Go 1.25+、Git、JDK 17、Android SDK 35、Build Tools 35.0.0。Go 首次构建需要 go.sum 锁定的 klauspost/compress 依赖（Zstandard 解码）及 akavel/rsrc v0.10.2（Windows 图标）。安装 Go、Git 后，在 Windows x64 上设置 JAVA_HOME 和 ANDROID_HOME，再执行：

```powershell
python build.py
Push-Location host
go vet .
go test -v -count=1 .
Pop-Location
python tests/host_smoke.py dist/AliceIsWatchingHost.exe
```

构建脚本在本机 `.prism-build` 保存签名材料，自行构建的签名与交付 APK 不同。Windows EXE 无商业代码签名。界面测试源见 `tests/MobileTest.java`，使用 Robolectric 4.14.1、JUnit 4.13.2、Android API 35 Native Graphics。

图标：项目图标由 THZH-Alice 的矢量 Q 头改编；三种来源标志仅用于分辨对应服务，分别来自 [OpenAI](https://openai.com/codex/)、[Antigravity](https://antigravity.google/assets/image/antigravity-logo.png) 和 [DSH Go Android](https://github.com/ccch1mneyyy/dsh-go/tree/main/app/android/app/src/main/res/mipmap-xxxhdpi)。这是独立客户端，并非三家产品的官方移动版。为延续旧版覆盖安装，保留原 Android 包名及本地配对存储标识。

参考：[T3 Code 的移动审批](https://github.com/pingdotgg/t3code)、[Paseo 的移动面板](https://github.com/getpaseo/paseo/blob/main/docs/mobile-panels.md)、[Sozoro 的长历史加载](https://github.com/K9i-0/sozoro/blob/main/docs/codex-large-history.md)、[Codex app-server](https://developers.openai.com/codex/app-server/)、[Antigravity Hooks](https://antigravity.google/docs/hooks/)、[Remote Control](https://antigravity.google/docs/remote-control/)、[ACP](https://antigravity.google/docs/ide/extensions/acp/)。
