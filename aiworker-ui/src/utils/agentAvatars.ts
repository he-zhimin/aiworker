/**
 * 数字员工头像。
 *
 * 头像素材：
 * - 内置 5 张黑白手绘人物（财务 / 研发 / 法务 / 行政 / 人事），avatar:1…5；
 * - OpenPeeps（CC0）24 张 Bust 头像，avatar:6…29。
 *
 * 以 `avatar:N` 的形式持久化到 `aiworker_agent.icon`，这样：
 * - 新建/编辑弹窗里选中的头像会跟随员工保存，刷新后不变；
 * - 聊天、直播、计划看板等复用 SkillIcon 的界面也能统一渲染；
 * - 未显式选择头像时，按名称 / 标签 / 岗位自动匹配一张。
 */
import avatar1 from '@/assets/avatars/agent-1.png'
import avatar2 from '@/assets/avatars/agent-2.png'
import avatar3 from '@/assets/avatars/agent-3.png'
import avatar4 from '@/assets/avatars/agent-4.png'
import avatar5 from '@/assets/avatars/agent-5.png'
import { deriveTagline, parsePrompt } from '@/utils/agentPromptProfile'

export type AgentAvatarGroup = 'builtin' | 'openpeeps'

export interface AgentAvatarPreset {
  /** 持久化到 aiworker_agent.icon 的值。 */
  value: string
  src: string
  /** 分组，选择器按组展示。 */
  group: AgentAvatarGroup
  /** i18n key，用于内置角色的名称。 */
  labelKey?: string
  /** OpenPeeps 等无角色语义的头像使用短标签。 */
  label?: string
}

const BUILTIN_PRESETS: AgentAvatarPreset[] = [
  { value: 'avatar:1', src: avatar1, group: 'builtin', labelKey: 'agents.avatar.finance' },
  { value: 'avatar:2', src: avatar2, group: 'builtin', labelKey: 'agents.avatar.legal' },
  { value: 'avatar:3', src: avatar3, group: 'builtin', labelKey: 'agents.avatar.admin' },
  { value: 'avatar:4', src: avatar4, group: 'builtin', labelKey: 'agents.avatar.hr' },
  { value: 'avatar:5', src: avatar5, group: 'builtin', labelKey: 'agents.avatar.engineer' },
]

// OpenPeeps 的 SVG 统一放在 assets/avatars/openpeeps，按文件名数字排序，
// 保证每次构建的 avatar:N 下标稳定。
const openpeepsModules = import.meta.glob<string>(
  '../assets/avatars/openpeeps/*.svg',
  { eager: true, query: '?url', import: 'default' },
)

const OPENPEEPS_PRESETS: AgentAvatarPreset[] = Object.entries(openpeepsModules)
  .sort(([a], [b]) => a.localeCompare(b, undefined, { numeric: true }))
  .map(([, src], i) => ({
    value: `avatar:${i + BUILTIN_PRESETS.length + 1}`,
    src,
    group: 'openpeeps' as const,
    label: `OP ${String(i + 1).padStart(2, '0')}`,
  }))

export const AGENT_AVATAR_PRESETS: AgentAvatarPreset[] = [
  ...BUILTIN_PRESETS,
  ...OPENPEEPS_PRESETS,
]

const AVATAR_VALUE_RE = /^avatar:(\d+)$/
const EXTERNAL_URL_RE = /^(https?:\/\/|\/)/

/** 角色关键词 → 预设下标。顺序即优先级。 */
const ROLE_RULES: Array<{ index: number; pattern: RegExp }> = [
  { index: 0, pattern: /财务|会计|出纳|税务|审计|finance|account|audit/i },
  { index: 4, pattern: /研发|开发|工程师|技术|前端|后端|架构|程序|dev|engineer|tech|developer/i },
  { index: 1, pattern: /法务|法律|合规|律师|legal|lawyer|compliance/i },
  { index: 2, pattern: /行政|运营|管理|助理|支持|admin|operation|assistant/i },
  { index: 3, pattern: /人事|人力|招聘|绩效|培训|hr|human\s*resource|recruit/i },
]

/** 是否是本模块管理且存在的预设头像值。 */
export function isAgentAvatarIcon(value: string | null | undefined): boolean {
  const match = AVATAR_VALUE_RE.exec((value || '').trim())
  if (!match) return false
  return Number(match[1]) >= 1 && Number(match[1]) <= AGENT_AVATAR_PRESETS.length
}

/** 头像角色匹配文本，卡片 / 选择器共用，保证同一员工在各处选中同一张图。 */
export interface AgentAvatarSubject {
  name?: string | null
  tags?: string | null
  title?: string | null
  description?: string | null
  systemPrompt?: string | null
}

export function agentAvatarRoleText(subject: AgentAvatarSubject | null | undefined): string {
  if (!subject) return ''
  const tagline = deriveTagline(parsePrompt(subject.systemPrompt || ''), subject.description || undefined)
  return [
    subject.name,
    subject.tags,
    subject.title,
    tagline,
    subject.description,
  ].filter(Boolean).join(' ')
}

/** 按 avatar:N 取图片地址；非法值返回 null。 */
export function agentAvatarSrcByIndex(index: number): string | null {
  return AGENT_AVATAR_PRESETS[index]?.src ?? null
}

/**
 * 解析卡片实际展示的头像地址。
 *
 * 优先级：显式预设 `avatar:N` → 外部图片 URL → 按角色关键词匹配 → 按 seed 稳定散列。
 */
export function resolveAgentAvatarSrc(
  icon: string | null | undefined,
  seed: string | number | null | undefined,
  role: string | null | undefined,
): string {
  const value = (icon || '').trim()
  const match = AVATAR_VALUE_RE.exec(value)
  if (match) {
    const preset = AGENT_AVATAR_PRESETS[Number(match[1]) - 1]
    if (preset) return preset.src
  }
  if (EXTERNAL_URL_RE.test(value)) {
    return value
  }

  const text = `${role || ''} ${value} ${seed ?? ''}`
  for (const rule of ROLE_RULES) {
    if (rule.pattern.test(text)) return AGENT_AVATAR_PRESETS[rule.index].src
  }

  const seedText = String(seed ?? '')
  let hash = 0
  for (let i = 0; i < seedText.length; i += 1) {
    hash = (hash * 31 + seedText.charCodeAt(i)) >>> 0
  }
  return AGENT_AVATAR_PRESETS[hash % AGENT_AVATAR_PRESETS.length].src
}