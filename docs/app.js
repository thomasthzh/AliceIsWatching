/* AliceIsWatching · Vanilla ES6 Interactive Companion Simulator & Site Controls */
(() => {
  'use strict';

  const AGENTS = {
    codex: {
      name: 'Codex',
      logo: './assets/codex.png',
      title: '优化长文阅读时的滚动体验',
      sub: '潮汐阅读器 / Codex · 01a26e90…be31',
      pref: 'GPT-6.3 Astra · Ultra · 按需审批',
      rtt: 'ETag 304 · 1.3s',
      chips: ['/mo', '/model', '/permissions', '/speed', '/status', '/diff'],
      feed: `
        <div class="msg-user">修复插图加载后阅读位置跳动的问题。</div>
        <div class="trace-pill">已执行 2 项操作 · app/Reader.java</div>
        <div class="msg-assistant">
          <p style="margin:0">已修复。现在用首个可见段落做锚点，不再按页面总高度计算阅读位置。</p>
          <div class="msg-code">
            <div class="msg-code-head"><span>JAVA</span><span>app/Reader.java</span></div>
            <pre>int top = anchor.getTop();
list.setSelectionFromTop(index, top);</pre>
          </div>
          <div class="sim-card">
            <div class="sim-card-head">
              <span>2 个未暂存文件</span>
              <span><span class="diff-add">+2</span> <span class="diff-del">-2</span></span>
            </div>
            <div style="color:#94a3b8;font-size:0.72rem;display:flex;justify-content:space-between;">
              <span>app/Reader.java</span><span><span class="diff-add">+1</span> <span class="diff-del">-1</span></span>
            </div>
            <div style="color:#94a3b8;font-size:0.72rem;display:flex;justify-content:space-between;margin-top:3px;">
              <span>app/Theme.java</span><span><span class="diff-add">+1</span> <span class="diff-del">-1</span></span>
            </div>
          </div>
        </div>
      `,
      commands: [
        { cmd: '/model', desc: '选择模型与推理强度（Ultra 独立于速度）' },
        { cmd: '/mo', desc: '快捷匹配 /model · GPT-6.3 Astra' },
        { cmd: '/permissions', desc: '按需审批 / 只读分析 / 严格审批 / 自动审查' },
        { cmd: '/speed', desc: '单轮速度：继承 / 标准 / Fast (priority)' },
        { cmd: '/status', desc: '核对历史与最近一轮请求参数' },
        { cmd: '/diff', desc: '查看暂存与未暂存 Git 差异' }
      ]
    },
    anti: {
      name: 'Antigravity',
      logo: './assets/anti.png',
      title: '梳理离线书架的同步逻辑',
      sub: '潮汐阅读器 / Antigravity App · e9124e7b…f542',
      pref: 'Hook 待接入 · 只读成果可浏览',
      rtt: 'PreInvocation · 记忆队列',
      chips: ['/tasks', '/plan', '/walkthrough', '@impl', '/overview'],
      feed: `
        <div class="msg-user">离线阅读时如何保证进度不丢失？</div>
        <div class="trace-pill">2 个执行步骤 · 只读产物</div>
        <div class="msg-assistant">
          <p style="margin:0">我把离线同步拆成了两步：先在本地保存阅读位置，网络恢复后再按书籍和章节合并。</p>
          <div class="sim-artifact-list">
            <div class="sim-artifact-item" data-open-cmd="/tasks">
              <div><strong>任务清单</strong><small>task.md · 已完成 2 / 4</small></div>
              <span style="color:#5eead4">›</span>
            </div>
            <div class="sim-artifact-item" data-open-cmd="/plan">
              <div><strong>实施计划</strong><small>implementation_plan.md · 256 KiB 上限</small></div>
              <span style="color:#5eead4">›</span>
            </div>
            <div class="sim-artifact-item" data-open-cmd="/walkthrough">
              <div><strong>验收记录</strong><small>walkthrough.md · 含评注引用</small></div>
              <span style="color:#5eead4">›</span>
            </div>
          </div>
          <p style="margin:0;font-size:0.71rem;color:#94a3b8;">上次接入 2 分钟前 · 不唤醒空闲会话</p>
        </div>
      `,
      commands: [
        { cmd: '/tasks', desc: '按进行中 / 待办 / 已完成展示 task.md' },
        { cmd: '/plan', desc: '打开实施计划 implementation_plan.md' },
        { cmd: '/walkthrough', desc: '查看验收记录 walkthrough.md' },
        { cmd: '@impl', desc: '向草稿插入 implementation_plan.md 引用' },
        { cmd: '/overview', desc: '项目总览与当前可读成果列表' }
      ]
    },
    dsh: {
      name: 'DeepSeek Harness',
      logo: './assets/dsh.png',
      title: '汇总阅读器性能检查',
      sub: 'DeepSeek Harness · 潮汐阅读器 · 本地 37b4c9',
      pref: 'DSH · 1 项进行中 · 流式 Zstd',
      rtt: '64 MiB 窗口',
      chips: ['/turns', '/todo', '/deliverables', '/trace', '/web'],
      feed: `
        <div class="dsh-tabs">
          <span class="is-active">任务 1/3</span>
          <span>交付 1</span>
          <span>轮次 1</span>
          <span>轨迹</span>
        </div>
        <div class="msg-user">帮我汇总阅读器的性能检查结果。</div>
        <div class="trace-pill">工具调用 · 2 项（仅展示摘要）</div>
        <div class="msg-assistant">
          <div class="sim-card">
            <div class="sim-card-head">
              <span>阅读器性能检查</span>
              <span style="color:#2563eb;font-size:0.7rem;">DSH</span>
            </div>
            <p style="margin:0 0 8px;font-size:0.75rem;color:#334155;">已核对滚动位置和历史记录加载逻辑。另有两项待安卓真机确认：</p>
            <div style="font-size:0.73rem;color:#475569;display:flex;flex-direction:column;gap:4px;">
              <span>○ 长图加载时的滚动帧率</span>
              <span>○ 弱网恢复后的首屏耗时</span>
            </div>
          </div>
          <p style="margin:0;font-size:0.71rem;color:#64748b;">发送与审批请转交官方 DSH Web 或第三方 DSH Go。</p>
        </div>
      `,
      commands: [
        { cmd: '/turns', desc: '查看已记录步骤、工具次数与 token 用量' },
        { cmd: '/todo', desc: '显示最后一次清单（含清空，≤100 项）' },
        { cmd: '/deliverables', desc: '按轮次查看交付物（≤64 个）' },
        { cmd: '/trace', desc: '定位当前已加载的原生事件消息' },
        { cmd: '/web', desc: '打开配置的官方 DSH Web HTTPS 入口' }
      ]
    }
  };

  const state = {
    agent: 'codex',
    offline: false,
    handoff: false,
    model: 'GPT-6.3 Astra',
    effort: 'Ultra',
    perm: '按需审批',
    speed: '继承',
    candIndex: 0
  };

  // DOM References
  const phoneFrame = document.getElementById('phoneFrame');
  const simModeBadge = document.getElementById('simModeBadge');
  const simAgentLogo = document.getElementById('simAgentLogo');
  const simSessionTitle = document.getElementById('simSessionTitle');
  const simSessionSub = document.getElementById('simSessionSub');
  const simFeed = document.getElementById('simFeed');
  const simQuickChips = document.getElementById('simQuickChips');
  const simInput = document.getElementById('simInput');
  const simSlashBtn = document.getElementById('simSlashBtn');
  const simSendBtn = document.getElementById('simSendBtn');
  const simCandidates = document.getElementById('simCandidates');
  const simSheet = document.getElementById('simSheet');
  const simSheetTitle = document.getElementById('simSheetTitle');
  const simSheetBody = document.getElementById('simSheetBody');
  const simSheetClose = document.getElementById('simSheetClose');
  const simPrefSummary = document.getElementById('simPrefSummary');
  const simRttTag = document.getElementById('simRttTag');
  const simBookmarkBtn = document.getElementById('simBookmarkBtn');
  const simBookmarkCount = document.getElementById('simBookmarkCount');
  const simOfflineBanner = document.getElementById('simOfflineBanner');
  const simOfflineSlots = document.getElementById('simOfflineSlots');
  const simHandoffBtn = document.getElementById('simHandoffBtn');
  const simHandoffBanner = document.getElementById('simHandoffBanner');
  const meterStatusText = document.getElementById('meterStatusText');
  const slot2 = document.getElementById('slot2');
  const toastEl = document.getElementById('toast');

  let toastTimer = null;
  function showToast(msg) {
    toastEl.textContent = msg;
    toastEl.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => {
      toastEl.hidden = true;
    }, 2400);
  }

  function updatePrefText() {
    if (state.agent === 'codex') {
      simPrefSummary.textContent = `${state.model} · ${state.effort} · ${state.perm}`;
    } else {
      simPrefSummary.textContent = AGENTS[state.agent].pref;
    }
    simRttTag.textContent = state.offline ? '离线只读' : AGENTS[state.agent].rtt;
  }

  function renderAgent(agentKey) {
    state.agent = agentKey;
    const cfg = AGENTS[agentKey];
    phoneFrame.dataset.agent = agentKey;
    simAgentLogo.src = cfg.logo;
    simAgentLogo.alt = cfg.name;
    simSessionTitle.textContent = cfg.title;
    simSessionSub.textContent = cfg.sub;
    simFeed.innerHTML = cfg.feed;
    updatePrefText();

    document.querySelectorAll('.agent-tab').forEach((btn) => {
      const active = btn.dataset.agent === agentKey;
      btn.classList.toggle('is-active', active);
      btn.setAttribute('aria-selected', String(active));
    });

    simQuickChips.innerHTML = cfg.chips
      .map((chip) => `<button type="button" class="qchip" data-chip="${chip}">${chip}</button>`)
      .join('');

    simQuickChips.querySelectorAll('.qchip').forEach((btn) => {
      btn.addEventListener('click', () => {
        const chip = btn.dataset.chip;
        simInput.value = chip;
        if (chip === '/mo') {
          showCandidates(chip);
          simInput.focus();
        } else {
          hideCandidates();
          runCommand(chip);
        }
      });
    });

    simFeed.querySelectorAll('[data-open-cmd]').forEach((el) => {
      el.addEventListener('click', () => runCommand(el.dataset.openCmd));
    });

    hideSheet();
    hideCandidates();
    simInput.value = '';
  }

  function appendFeedNote(text) {
    const note = document.createElement('div');
    note.className = 'msg-draft-toast';
    note.textContent = text;
    simFeed.appendChild(note);
    simFeed.scrollTop = simFeed.scrollHeight;
  }

  function openSheet(title, html) {
    simSheetTitle.textContent = title;
    simSheetBody.innerHTML = html;
    simSheet.hidden = false;
  }

  function hideSheet() {
    simSheet.hidden = true;
  }

  function hideCandidates() {
    simCandidates.hidden = true;
  }

  function getFilteredCommands(raw) {
    const q = raw.trim().toLowerCase();
    const list = AGENTS[state.agent].commands;
    if (!q || q === '/') return list;
    if (q.startsWith('@')) {
      return [
        { cmd: '@impl', desc: 'implementation_plan.md（Antigravity 成果）' },
        { cmd: '@Reader.java', desc: 'app/Reader.java（Git 已跟踪）' },
        { cmd: '@Theme.java', desc: 'app/Theme.java（Git 已跟踪）' }
      ].filter((c) => c.cmd.toLowerCase().includes(q) || c.desc.toLowerCase().includes(q));
    }
    return list.filter((c) => c.cmd.toLowerCase().includes(q) || c.desc.toLowerCase().includes(q));
  }

  function showCandidates(raw) {
    const matches = getFilteredCommands(raw);
    if (!matches.length) {
      hideCandidates();
      return;
    }
    state.candIndex = 0;
    simCandidates.innerHTML = matches
      .map(
        (m, idx) =>
          `<button type="button" class="cand-item ${idx === 0 ? 'is-active' : ''}" data-cmd="${m.cmd}" role="option"><strong>${m.cmd}</strong><span>${m.desc}</span></button>`
      )
      .join('');
    simCandidates.hidden = false;

    simCandidates.querySelectorAll('.cand-item').forEach((btn) => {
      btn.addEventListener('click', () => {
        const cmd = btn.dataset.cmd;
        simInput.value = cmd;
        hideCandidates();
        runCommand(cmd);
      });
    });
  }

  function runCommand(rawCmd) {
    const cmd = rawCmd.trim();
    if (!cmd) return;
    hideCandidates();

    if (cmd.startsWith('//')) {
      appendFeedNote(`字面文本（未拦截为命令）：${cmd.slice(1)}`);
      simInput.value = '';
      return;
    }

    if (cmd === '@impl') {
      appendFeedNote('已将引用插入草稿：@implementation_plan.md（不附带原文件全文）');
      simInput.value = '';
      return;
    }

    if (cmd.startsWith('@')) {
      appendFeedNote(`已插入路径引用：${cmd}（仅引用路径，不作为附件发送）`);
      simInput.value = '';
      return;
    }

    if (cmd === '/mo' || cmd === '/model') {
      const levels = ['Low', 'Medium', 'High', 'Extra High', 'Max', 'Ultra', 'Persistent'];
      openSheet(
        `推理强度 · ${state.model}`,
        `<p style="margin:0 0 4px;font-size:0.71rem;color:#94a3b8;">Ultra 是推理深度档位，与响应速度独立。</p>` +
          levels
            .map(
              (lv) =>
                `<button type="button" class="sheet-option ${state.effort === lv ? 'is-selected' : ''}" data-effort="${lv}">
                  <span><strong>${lv}</strong>${lv === 'Ultra' ? '<small>适合拆分的复杂任务，可并行委派子代理</small>' : lv === 'Medium' ? '<small>模型默认</small>' : ''}</span>
                  <span class="badge-tag">${state.effort === lv ? '当前' : '切换'}</span>
                </button>`
            )
            .join('')
      );
      simSheetBody.querySelectorAll('[data-effort]').forEach((btn) => {
        btn.addEventListener('click', () => {
          state.effort = btn.dataset.effort;
          updatePrefText();
          hideSheet();
          appendFeedNote(`模拟偏好已更新：${state.model} · ${state.effort}`);
        });
      });
      return;
    }

    if (cmd === '/permissions') {
      if (state.offline) {
        openSheet('离线只读保护', `<div class="sheet-option"><div><strong>当前处于加密离线收藏</strong><small>离线模式只允许阅读、搜索与起草，不含 Git、审批与执行权限。</small></div></div>`);
        return;
      }
      const perms = [
        { k: '只读分析', d: 'read-only · 不批准沙箱外命令' },
        { k: '按需审批', d: 'workspace-write + on-request · 路由到本人' },
        { k: '严格审批', d: 'workspace-write + untrusted · 非信任命令需申请' },
        { k: '自动审查', d: 'on-request + auto_review · 需电脑另开 CodexAutoReview' }
      ];
      openSheet(
        '权限与审批',
        perms
          .map(
            (p) =>
              `<button type="button" class="sheet-option ${state.perm === p.k ? 'is-selected' : ''}" data-perm="${p.k}">
                <div><strong>${p.k}</strong><small>${p.d}</small></div>
                <span class="badge-tag">${state.perm === p.k ? '已选' : '选择'}</span>
              </button>`
          )
          .join('')
      );
      simSheetBody.querySelectorAll('[data-perm]').forEach((btn) => {
        btn.addEventListener('click', () => {
          state.perm = btn.dataset.perm;
          updatePrefText();
          hideSheet();
          appendFeedNote(`模拟审批策略已更新：${state.perm}（仅影响手机发起的新轮次）`);
        });
      });
      return;
    }

    if (cmd === '/speed') {
      const tiers = [
        { k: '继承', d: '继承线程速度，不传 serviceTierForTurn' },
        { k: '标准', d: '传 default' },
        { k: 'Fast', d: '传 priority · 确认发送后立即消耗选择' }
      ];
      openSheet(
        `单轮速度 · ${state.model}`,
        `<p style="margin:0 0 4px;font-size:0.71rem;color:#94a3b8;">注：本机观测 6.3 Astra 支持 Fast，不含 Ultrafast。</p>` +
          tiers
            .map(
              (t) =>
                `<button type="button" class="sheet-option ${state.speed === t.k ? 'is-selected' : ''}" data-speed="${t.k}">
                  <div><strong>${t.k}</strong><small>${t.d}</small></div>
                  <span class="badge-tag">${state.speed === t.k ? '当前' : '选用'}</span>
                </button>`
            )
            .join('')
      );
      simSheetBody.querySelectorAll('[data-speed]').forEach((btn) => {
        btn.addEventListener('click', () => {
          state.speed = btn.dataset.speed;
          hideSheet();
          appendFeedNote(`单轮速度设为：${state.speed}（本地演示，不实际计费）`);
        });
      });
      return;
    }

    if (cmd === '/status') {
      openSheet(
        '会话状态核对',
        `<div class="sheet-option"><div><strong>模型与推理</strong><small>${state.model} · ${state.effort}</small></div><span class="badge-tag">下次请求</span></div>
         <div class="sheet-option"><div><strong>权限策略</strong><small>${state.perm}</small></div><span class="badge-tag">网关约束</span></div>
         <div class="sheet-option"><div><strong>单轮速度</strong><small>${state.speed}</small></div><span class="badge-tag">独立菜单</span></div>
         <div class="sheet-option"><div><strong>离线状态</strong><small>${state.offline ? '已收藏 · 只读 AES-GCM（最多 3 条）' : '实时演示数据（无真实模型调用）'}</small></div></div>`
      );
      return;
    }

    if (cmd === '/diff') {
      if (state.offline) {
        openSheet('离线模式限制', `<div class="sheet-option"><div><strong>不可查看实时 Git 差异</strong><small>离线收藏仅保存 ≤32 条消息节选，不包含 Git 与执行权限。</small></div></div>`);
        return;
      }
      openSheet(
        'Git 工作区差异（演示）',
        `<div class="sheet-option"><div><strong class="mono">app/Reader.java</strong><small>未暂存 · 首可见段落锚点修复</small></div><span class="badge-tag">+1 / -1</span></div>
         <div class="sheet-option"><div><strong class="mono">app/Theme.java</strong><small>未暂存 · 暗色对比度微调</small></div><span class="badge-tag">+1 / -1</span></div>`
      );
      return;
    }

    if (cmd === '/tasks') {
      const tasks = [
        { s: '进行中', t: '双设备冲突时提示选择' },
        { s: '待办', t: '断网重试与回放' },
        { s: '已完成', t: '落盘阅读位置' },
        { s: '已完成', t: '离线重试' }
      ];
      openSheet(
        'Antigravity · 任务进度 (task.md)',
        tasks
          .map(
            (item) =>
              `<button type="button" class="sheet-option" data-task-text="[${item.s}] ${item.t}">
                <div><strong>${item.t}</strong><small>点选追加到反馈草稿（不写回原文件）</small></div>
                <span class="badge-tag">${item.s}</span>
              </button>`
          )
          .join('')
      );
      simSheetBody.querySelectorAll('[data-task-text]').forEach((btn) => {
        btn.addEventListener('click', () => {
          hideSheet();
          appendFeedNote(`已追加到草稿：${btn.dataset.taskText}`);
        });
      });
      return;
    }

    if (cmd === '/plan' || cmd === '/walkthrough' || cmd === '/overview') {
      const map = {
        '/plan': ['implementation_plan.md', '分两步落盘：本地 SQLite 锚点 → 恢复后按书/章合并，单文件预览上限 96 KiB。'],
        '/walkthrough': ['walkthrough.md', '已验证插图延迟加载、章末跳转与页面重建后的草稿保留。'],
        '/overview': ['项目总览 · 潮汐阅读器', '发现 3 份可读成果（task.md、implementation_plan.md、walkthrough.md），Hook 当前为待接入状态。']
      };
      const [title, desc] = map[cmd];
      openSheet(title, `<div class="sheet-option"><div><strong>${title}</strong><small>${desc}</small></div></div>`);
      return;
    }

    if (cmd === '/turns') {
      openSheet(
        'DSH · 轮次记录（最近 48 轮上限）',
        `<button type="button" class="sheet-option" data-jump="46">
           <div><strong>第 46 轮 · 汇总阅读器性能检查结果</strong><small>3 步 · 2 次工具调用 · 0 次失败 · 1540 / 385 tokens</small></div>
           <span class="badge-tag">完成</span>
         </button>
         <button type="button" class="sheet-option" data-jump="45">
           <div><strong>第 45 轮 · 核对长列表回收策略</strong><small>2 步 · 1 次工具调用 · 0 次失败 · 980 / 260 tokens</small></div>
           <span class="badge-tag">完成</span>
         </button>`
      );
      simSheetBody.querySelectorAll('[data-jump]').forEach((btn) => {
        btn.addEventListener('click', () => {
          hideSheet();
          appendFeedNote(`已模拟定位回第 ${btn.dataset.jump} 轮原提问`);
        });
      });
      return;
    }

    if (cmd === '/todo') {
      openSheet(
        'DSH · 最后一次清单 (todo/write)',
        `<div class="sheet-option"><div><strong>长图加载滚动帧率确认</strong><small>待真机验证</small></div><span class="badge-tag">进行中</span></div>
         <div class="sheet-option"><div><strong>弱网恢复首屏耗时统计</strong><small>已完成合成基准</small></div><span class="badge-tag">待办</span></div>
         <div class="sheet-option"><div><strong>阅读器锚点逻辑核对</strong><small>已记录至会话事件</small></div><span class="badge-tag">已完成</span></div>`
      );
      return;
    }

    if (cmd === '/deliverables') {
      openSheet(
        'DSH · 交付物（≤64 个）',
        `<div class="sheet-option"><div><strong>perf-report-summary.md</strong><small>第 46 轮呈递 · 仅展示文件名与说明，不授予外部读取权限</small></div><span class="badge-tag">引用</span></div>`
      );
      return;
    }

    if (cmd === '/trace' || cmd === '/web') {
      openSheet(
        cmd === '/trace' ? 'DSH · 事件轨迹' : 'DSH · 外部入口',
        cmd === '/trace'
          ? `<div class="sheet-option"><div><strong>已加载窗口事件</strong><small>流式 Zstd 解码（上限 64 MiB 窗口），不落盘明文副本。</small></div></div>`
          : `<div class="sheet-option"><div><strong>官方 DSH Web / 第三方 DSH Go</strong><small>需配置 HTTPS 入口或手动启动客户端选择主机与会话，本应用不代登录。</small></div></div>`
      );
      return;
    }

    appendFeedNote(`本地演示已接收指令：${cmd}（未发送给模型）`);
    simInput.value = '';
  }

  // Wire Agent Tabs
  document.querySelectorAll('.agent-tab').forEach((btn) => {
    btn.addEventListener('click', () => renderAgent(btn.dataset.agent));
  });

  // Wire Composer
  simSlashBtn.addEventListener('click', () => {
    simInput.value = '/';
    showCandidates('/');
    simInput.focus();
  });

  simInput.addEventListener('input', () => {
    const val = simInput.value;
    if (val.startsWith('/') || val.startsWith('@')) {
      showCandidates(val);
    } else {
      hideCandidates();
    }
  });

  simInput.addEventListener('keydown', (e) => {
    if (!simCandidates.hidden) {
      const items = [...simCandidates.querySelectorAll('.cand-item')];
      if (e.key === 'ArrowDown') {
        e.preventDefault();
        state.candIndex = (state.candIndex + 1) % items.length;
        items.forEach((it, i) => it.classList.toggle('is-active', i === state.candIndex));
        return;
      }
      if (e.key === 'ArrowUp') {
        e.preventDefault();
        state.candIndex = (state.candIndex - 1 + items.length) % items.length;
        items.forEach((it, i) => it.classList.toggle('is-active', i === state.candIndex));
        return;
      }
      if (e.key === 'Tab' && items[state.candIndex]) {
        e.preventDefault();
        simInput.value = items[state.candIndex].dataset.cmd;
        hideCandidates();
        return;
      }
      if (e.key === 'Escape') {
        e.preventDefault();
        hideCandidates();
        return;
      }
    }
    if (e.key === 'Enter') {
      e.preventDefault();
      if (!simCandidates.hidden) {
        const active = simCandidates.querySelector('.cand-item.is-active');
        if (active) {
          const cmd = active.dataset.cmd;
          simInput.value = cmd;
          runCommand(cmd);
          return;
        }
      }
      runCommand(simInput.value);
    }
  });

  simSendBtn.addEventListener('click', () => runCommand(simInput.value || '/status'));
  simSheetClose.addEventListener('click', hideSheet);

  // Encrypted Offline Bookmark Toggle (explicit 3-session cap / read-only)
  simBookmarkBtn.addEventListener('click', () => {
    state.offline = !state.offline;
    phoneFrame.dataset.offline = String(state.offline);
    simBookmarkBtn.setAttribute('aria-pressed', String(state.offline));
    simOfflineBanner.hidden = !state.offline;
    simModeBadge.textContent = state.offline ? '离线只读' : '离线演示';
    const slotsText = state.offline ? '2/3' : '1/3';
    simBookmarkCount.textContent = slotsText;
    simOfflineSlots.textContent = slotsText;
    slot2.classList.toggle('is-filled', state.offline);
    meterStatusText.textContent = state.offline
      ? '2 / 3 · 只读 AES-GCM（上限 3 条）'
      : '1 / 3 · 只读 AES-GCM';
    updatePrefText();
    showToast(
      state.offline
        ? '已加入加密离线收藏（2/3 条 · 只读 · 不含 Git / 审批 / 执行）'
        : '已退出离线收藏预览（1/3 条）'
    );
  });

  // Desktop Handoff Toggle (H 1 2)
  simHandoffBtn.addEventListener('click', () => {
    state.handoff = !state.handoff;
    simHandoffBtn.setAttribute('aria-pressed', String(state.handoff));
    simHandoffBanner.hidden = !state.handoff;
    showToast(state.handoff ? '已模拟电脑交接 H 1 2 · 15 分钟有效' : '已取消电脑交接');
  });

  // Topology Flow Switcher
  const topoDetailMap = {
    read: {
      badge: 'ETag / 304 · 32 条/页增量',
      html: '<strong>历史读取 · ETag 304</strong>：前台会话页约 <code>1.3s</code>、其他页面约 <code>3.1s</code> 检查更新，未变返回 <code>304</code>；按字节游标反向分页（每页 32 条，单会话保留 320 条原始记录），不建持久化全文索引。'
    },
    pair: {
      badge: '12 位一次性码 · 10 min / ≤8 次',
      html: '<strong>一次性配对 · 12 位码</strong>：Windows Host 启动时生成 12 位配对码（10 分钟有效、最多尝试 8 次）。授权仅保存在网关内存，按 <code>P</code> 可作废旧连接并重发新码，重启网关即失效。'
    },
    approval: {
      badge: '请求 ID 核对 · 不自动重试',
      html: '<strong>审批 / 交接 · 防重回执</strong>：发送、审批、中断与撤回前先记录请求标识；回包丢失时只核对回执不重复提交。审批 2 分钟未处理自动拒绝，桌面交接 <code>H 1 2</code> 有效期 15 分钟。'
    }
  };

  const topoBadgeText = document.getElementById('topoBadgeText');
  const topoDetail = document.getElementById('topoDetail');
  document.querySelectorAll('.topo-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      const flow = btn.dataset.flow;
      document.querySelectorAll('.topo-btn').forEach((b) => {
        const active = b === btn;
        b.classList.toggle('is-active', active);
        b.setAttribute('aria-selected', String(active));
      });
      topoBadgeText.textContent = topoDetailMap[flow].badge;
      topoDetail.innerHTML = topoDetailMap[flow].html;
    });
  });

  // Copy Buttons
  document.querySelectorAll('.copy-btn').forEach((btn) => {
    btn.addEventListener('click', async () => {
      let text = btn.dataset.copyText || '';
      if (!text && btn.dataset.copyTarget) {
        const target = document.getElementById(btn.dataset.copyTarget);
        text = target ? target.textContent.trim() : '';
      }
      if (!text) return;
      try {
        await navigator.clipboard.writeText(text);
        showToast('已复制到剪贴板');
      } catch {
        const ta = document.createElement('textarea');
        ta.value = text;
        ta.style.position = 'fixed';
        ta.style.opacity = '0';
        document.body.appendChild(ta);
        ta.select();
        document.execCommand('copy');
        ta.remove();
        showToast('已复制到剪贴板');
      }
    });
  });

  // Gallery Lightbox
  const cards = [...document.querySelectorAll('.shot-card')];
  const lightbox = document.getElementById('lightbox');
  const lightboxImg = document.getElementById('lightboxImg');
  const lightboxCaption = document.getElementById('lightboxCaption');
  let currentShot = 0;

  function openLightbox(idx) {
    currentShot = (idx + cards.length) % cards.length;
    const card = cards[currentShot];
    lightboxImg.src = card.dataset.full;
    lightboxImg.alt = card.dataset.caption;
    lightboxCaption.textContent = card.dataset.caption;
    lightbox.hidden = false;
  }

  function closeLightbox() {
    lightbox.hidden = true;
  }

  cards.forEach((card, i) => {
    card.addEventListener('click', () => openLightbox(i));
  });

  document.getElementById('lightboxClose').addEventListener('click', closeLightbox);
  document.getElementById('lightboxPrev').addEventListener('click', () => openLightbox(currentShot - 1));
  document.getElementById('lightboxNext').addEventListener('click', () => openLightbox(currentShot + 1));
  lightbox.addEventListener('click', (e) => {
    if (e.target === lightbox) closeLightbox();
  });

  document.addEventListener('keydown', (e) => {
    if (lightbox.hidden) return;
    if (e.key === 'Escape') closeLightbox();
    if (e.key === 'ArrowLeft') openLightbox(currentShot - 1);
    if (e.key === 'ArrowRight') openLightbox(currentShot + 1);
  });

  // Mobile Menu Toggle
  const menuToggle = document.getElementById('menuToggle');
  const siteNav = document.getElementById('siteNav');
  menuToggle.addEventListener('click', () => {
    const open = siteNav.classList.toggle('is-open');
    menuToggle.setAttribute('aria-expanded', String(open));
  });
  siteNav.querySelectorAll('a').forEach((a) => {
    a.addEventListener('click', () => {
      siteNav.classList.remove('is-open');
      menuToggle.setAttribute('aria-expanded', 'false');
    });
  });

  // Initialize simulator
  renderAgent('codex');
})();
