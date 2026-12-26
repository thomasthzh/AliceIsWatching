// @ts-check
/**
 * AliceIsWatching External Extension (`alice-watching`) v2.1.0
 *
 * Pure sandbox-compliant AL-1S Cordis Marketplace plugin:
 *  - Zero Node built-in module imports, zero filesystem/process/network I/O, zero raw HTML sinks.
 *  - Passes declarative `artId` references only (consuming co-located `art-assets.mjs` metadata).
 *  - Scoped strictly to `/__alice/ext/alice-watching/*`.
 *  - Automatically detects if official builtin `watching` service (#10) is mounted and yields
 *    gracefully without creating duplicate gateway loops or conflicting UI controls.
 *  - Enforces honest 3-axis status tones (zero hardcoded fake-green status on standby/offline).
 *  - Releases 100% of registered resources via `ctx.effect()` LIFO cleanup on dispose.
 */
import { ART_ASSETS_VERSION, QR_FRAME_META, canonicalMarkId } from './art-assets.mjs'

const DEFAULT_CONFIG = Object.freeze({
  yieldWhenBuiltinActive: true,
  labelPrefix: 'AliceIsWatching',
  hostPort: 47821,
})

function safeReadService(ctx, key) {
  try {
    const val = ctx?.[key]
    return val && typeof val === 'object' ? val : null
  } catch {
    return null
  }
}

export default (() => {
  let cfg = { ...DEFAULT_CONFIG }
  let builtinDetected = false
  let yielded = false
  let requestCount = 0

  const getArtIds = (builtinState = null) => {
    const transportState = String(builtinState?.transportState || 'offline')
    const icon = builtinState?.quarantined
      ? 'bridge_frozen'
      : (transportState === 'live-connected'
          ? 'bridge_live'
          : (transportState === 'discovered' ? 'dashed_ring' : 'bridge_offline'))
    return {
      brand: canonicalMarkId('alice'),
      icon,
      qrIcon: 'qr',
      scene: transportState === 'live-connected' ? 'network_hub' : 'first_pair',
    }
  }

  const getSnapshot = (builtinState = null) => ({
    plugin: 'alice-watching',
    version: '2.1.0',
    artAssetsVersion: ART_ASSETS_VERSION,
    protocol: 'v2',
    builtinDetected,
    yielded,
    mode: yielded ? 'yielded-to-builtin' : 'extension-standby',
    hostPort: cfg.hostPort,
    requestCount,
    artId: getArtIds(builtinState),
    qrFrameMeta: QR_FRAME_META,
  })

  const applyConfig = (newConfig = {}) => {
    if (typeof newConfig.yieldWhenBuiltinActive === 'boolean') {
      cfg.yieldWhenBuiltinActive = newConfig.yieldWhenBuiltinActive
    }
    if (typeof newConfig.labelPrefix === 'string' && newConfig.labelPrefix.trim()) {
      cfg.labelPrefix = newConfig.labelPrefix.trim().slice(0, 48)
    }
    if (Number.isInteger(newConfig.hostPort) && newConfig.hostPort >= 1024 && newConfig.hostPort <= 65535) {
      cfg.hostPort = newConfig.hostPort
    }
    yielded = builtinDetected && cfg.yieldWhenBuiltinActive
  }

  return {
    name: 'alice-watching',
    displayName: 'AliceIsWatching 多端守护扩展',
    description: '沙盒化多端守护控制面扩展：内置官方插件 #10 启用时自动退让，仅传递声明式 artId 与只读协议 v2 状态。',
    category: 'external',
    version: '2.1.0',
    inject: {
      required: ['ui'],
      optional: ['http', 'watching', 'radar'],
    },
    provides: ['aliceWatchingExt'],
    defaultConfig: { ...DEFAULT_CONFIG },

    getMetrics() {
      return getSnapshot()
    },

    onConfigUpdate(newConfig = {}) {
      applyConfig(newConfig)
    },

    apply(ctx, config = {}) {
      const builtinWatching = safeReadService(ctx, 'watching')
      builtinDetected = Boolean(builtinWatching)
      applyConfig(config)

      const readBuiltinState = () => {
        if (!builtinWatching || typeof builtinWatching.getState !== 'function') return null
        try {
          const st = builtinWatching.getState()
          return st && typeof st === 'object'
            ? {
                mode: String(st.mode || 'standby'),
                transportState: String(st.transportState || 'offline'),
                quarantined: Boolean(st.quarantined),
                port: Number(st.port || cfg.hostPort),
              }
            : null
        } catch {
          return null
        }
      }

      ctx.effect(() => ctx.provide('aliceWatchingExt', Object.freeze({
        version: '2.1.0',
        artAssetsVersion: ART_ASSETS_VERSION,
        isYielded: () => yielded,
        getSnapshot: () => getSnapshot(readBuiltinState()),
        getBuiltinState: readBuiltinState,
      })))

      if (ctx.ui && typeof ctx.ui.registerStatusPill === 'function') {
        ctx.effect(() => ctx.ui.registerStatusPill({
          id: 'alice-watching.ext.status',
          owner: 'alice-watching',
          label: cfg.labelPrefix,
          value: yielded ? '内置接管中' : '扩展只读待机',
          tone: yielded ? 'accent' : 'muted',
          order: 94,
        }))
      }

      if (!yielded && ctx.ui && typeof ctx.ui.registerCard === 'function') {
        ctx.effect(() => ctx.ui.registerCard({
          id: 'alice-watching.ext.card',
          owner: 'alice-watching',
          title: 'AliceIsWatching v2.1 市场扩展',
          subtitle: '沙盒只读桥接面板 · 声明式 artId · 唯一 Go Host 网关 (:47821)',
          badge: 'SANDBOX',
          badgeTone: 'accent',
          order: 94,
          fields: [
            { label: '协议与视觉母版', value: `Protocol v2 · Art v${ART_ASSETS_VERSION} (零伪绿)`, tone: 'accent' },
            { label: '内置插件状态', value: builtinDetected ? '已检出内置 #10 watching' : '未启用内置 watching (扩展只读待机)', tone: 'muted' },
            { label: '扩展路由', value: 'GET /__alice/ext/alice-watching/status', tone: 'muted' },
          ],
          actions: [],
        }, 'alice-watching'))
      }

      if (ctx.ui && typeof ctx.ui.registerCommand === 'function') {
        ctx.effect(() => ctx.ui.registerCommand({
          id: 'alice-watching.ext.inspect',
          owner: 'alice-watching',
          title: '查看 AliceIsWatching 扩展状态',
          subtitle: 'GET /__alice/ext/alice-watching/status',
          tab: 'armory',
          action: 'refresh',
        }))
      }

      if (ctx.http && typeof ctx.http.route === 'function') {
        ctx.effect(() => ctx.http.route('GET', '/__alice/ext/alice-watching/status', (_req, res) => {
          requestCount++
          const builtinState = readBuiltinState()
          const payload = JSON.stringify({
            ok: true,
            ...getSnapshot(builtinState),
            builtinState,
          })
          if (res && typeof res === 'object' && 'writeHead' in res && 'end' in res) {
            const httpRes = /** @type {{ writeHead: (code: number, headers: Record<string, string>) => void, end: (body: string) => void }} */ (res)
            httpRes.writeHead(200, { 'content-type': 'application/json; charset=utf-8' })
            httpRes.end(payload)
            return
          }
          return payload
        }))
      }
    },
  }
})()
