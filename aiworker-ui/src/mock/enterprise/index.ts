// Enterprise demo fixtures. Production builds hide them unless
// VITE_ENABLE_DEMO_DATA=true is set explicitly.

export const demoEnabled = import.meta.env.DEV || import.meta.env.VITE_ENABLE_DEMO_DATA === 'true'

export interface Person { name: string; role: string; kind: 'decider' | 'influencer' | 'user' | 'procurement'; short: string }
export interface AccountEvent { id: string; kind: 'news' | 'hiring' | 'funding' | 'product' | 'meeting' | 'doc' | 'competitor'; summary: string; source: string; at: string }
export interface Action { priority: 'high' | 'medium' | 'low'; when: string; title: string; rationale: string }
export interface Account {
  id: string
  name: string
  short: string
  industry: string
  region: string
  stage: 'prospect' | 'qualified' | 'proposal' | 'negotiation' | 'won'
  aum: string
  score: number
  scoreDelta: string
  color: string
  people: Person[]
  events: AccountEvent[]
  actions: Action[]
}

export interface Clause {
  id: string
  type: string
  risk: 'high' | 'medium' | 'low'
  location: string
  quote: string
  deviation: string
  suggestion: string
  playbookQuote: string
  playbookRef: string
  precedents: { contract: string; outcome: string }[]
  confidence: string
  model: string
}
export interface ChainStep { who: string; note: string; at: string | null; done: boolean }
export interface ReviewCase {
  id: string
  title: string
  counterparty: string
  version: string
  value: string
  line: string
  risk: 'high' | 'medium' | 'low'
  status: 'ai_reviewed' | 'pending_legal' | 'approved'
  clauses: Clause[]
  chain: ChainStep[]
}

export interface ApprovalItem {
  id: string
  kind: 'contract' | 'tool' | 'transformation' | 'access'
  risk: 'high' | 'medium' | 'low'
  title: string
  requester: string
  target: string
  reason: string
  evidence: string
  sla: string
  mine: boolean
}

export interface AuditEvent {
  id: string
  time: string
  date: string
  kind: 'review' | 'approve' | 'reject' | 'tool' | 'access' | 'modify' | 'agent'
  actor: string
  system?: string
  summary: string
  evidence?: string
}

export interface QueueItem {
  id: string
  title: string
  type: string
  owner: string
  eta: string
  risk: 'high' | 'medium' | 'low'
  status: 'ai_reviewed' | 'pending_legal' | 'approved' | 'signal'
}
export interface Evidence { id: string; quote: string; source: string; age: string; kind: 'playbook' | 'precedent' | 'source' }

const emptyAccount: Account = {
  id: '__empty__', name: '—', short: '—', industry: '—', region: '—', stage: 'prospect',
  aum: '—', score: 0, scoreDelta: '—', color: 'transparent', people: [], events: [], actions: [],
}

const emptyCase: ReviewCase = {
  id: '__empty__', title: '—', counterparty: '—', version: '—', value: '—', line: '—',
  risk: 'low', status: 'ai_reviewed', clauses: [], chain: [],
}

const accounts: Account[] = [
  {
    id: 'acme',
    name: 'Acme Corp',
    short: 'AC',
    industry: '电商 SaaS',
    region: '北美 · SF',
    stage: 'negotiation',
    aum: '¥12M / 年',
    score: 82,
    scoreDelta: '+8 (本周)',
    color: 'linear-gradient(135deg, #3370ff, #ebb08f)',
    people: [
      { name: '陈博士', role: 'CTO（新上任）', kind: 'decider', short: '陈' },
      { name: 'Marcus Lee', role: 'VP Engineering', kind: 'influencer', short: 'M' },
      { name: '张工', role: 'Senior Architect', kind: 'user', short: '张' },
      { name: 'Janet Wu', role: 'Procurement', kind: 'procurement', short: 'J' },
    ],
    events: [
      { id: 'e1', kind: 'hiring', summary: 'Acme 在 LinkedIn 招聘 Privacy Counsel（4 个职位），暗示其加速合规建设', source: 'LinkedIn 信号 · 自动抓取', at: '6 小时前' },
      { id: 'e2', kind: 'news', summary: 'CEO 在 Acme 季度会上发言：「2026 H1 我们要把基础设施全部上云」', source: '官方季报 · 第 4 页', at: '今天 10:30' },
      { id: 'e3', kind: 'meeting', summary: '与陈博士第二轮电话会议：CTO 明确关心数据驻留 + 私有部署能力', source: '会议纪要 · 销售记录', at: '昨天 16:00' },
      { id: 'e4', kind: 'competitor', summary: 'Acme 在采购系统中出现 Zerto 的 POC 记录，需高度警惕', source: '竞品信号 · Crunchbase', at: '前天' },
      { id: 'e5', kind: 'doc', summary: '内部资料库上传了 Acme 2025 年技术架构白皮书，识别出 7 个潜在切入点', source: '客户库 · Acme.pdf', at: '前天' },
      { id: 'e6', kind: 'funding', summary: 'Acme 完成 D 轮融资 $80M，准备扩张到欧洲', source: 'TechCrunch · 报道', at: '上周' },
    ],
    actions: [
      { priority: 'high', when: '今天', title: '把私有部署方案 PDF 发给陈博士', rationale: '陈博士在最近一次会议明确关心数据驻留；上次会议的 follow-up 还没发' },
      { priority: 'high', when: '本周', title: '约 Marcus Lee 一次技术评审会', rationale: 'VP Eng 是关键影响者；Zerto POC 信号意味着我们时间窗口在缩短' },
      { priority: 'medium', when: '本周', title: '把 Acme 案例对标到 BlueWave 上线案例', rationale: '同业（电商 SaaS）有类似业务量级，可作为 case study' },
      { priority: 'low', when: '下周', title: '回应 Acme 季报中的"上云"信号，发布一篇 thought leadership', rationale: '内容营销渠道可放大该机会信号' },
    ],
  },
  {
    id: 'bluewave', name: 'BlueWave Tech', short: 'BW', industry: '金融科技', region: '香港',
    stage: 'won', aum: '¥8M / 年', score: 91, scoreDelta: '+2',
    color: 'linear-gradient(135deg, #184a45, #4a8c84)', people: [], events: [], actions: [],
  },
  {
    id: 'finchen', name: 'FinChen 金融', short: 'FC', industry: '银行业', region: '上海',
    stage: 'qualified', aum: '潜在 ¥20M', score: 64, scoreDelta: '-3',
    color: 'linear-gradient(135deg, #9b7d6c, #d9cec2)', people: [], events: [], actions: [],
  },
  {
    id: 'zerto-prospect', name: 'Vertex Logistics', short: 'VL', industry: '物流', region: '深圳',
    stage: 'prospect', aum: '潜在 ¥4M', score: 38, scoreDelta: '-12',
    color: 'linear-gradient(135deg, #cdbdad, #ebe3db)', people: [], events: [], actions: [],
  },
]

const cases: ReviewCase[] = [
  {
    id: 'msa-acme-2026q2',
    title: 'Acme Corp - MSA 续约',
    counterparty: 'Acme Corp (买方)',
    version: 'v3.2 · 2026-Q2',
    value: '合同价值 ¥12M / 3 年',
    line: '业务线：企业版 SaaS',
    risk: 'high',
    status: 'ai_reviewed',
    clauses: [
      {
        id: 'c1', type: '赔偿条款', risk: 'high', location: '第 8.2 条 · 第 14 页',
        quote: '乙方应赔偿甲方因履行本协议产生的全部直接和间接损失，包括但不限于利润损失、商誉损失和惩罚性赔偿，无上限',
        deviation: '我司 Legal Playbook 要求赔偿上限不超过 12 个月服务费，且明确排除惩罚性赔偿与间接损失',
        suggestion: '改为：乙方对甲方的赔偿责任总额不超过本协议项下最近 12 个月支付的服务费总额；任何一方均不对另一方的间接损失、利润损失或惩罚性赔偿承担责任。',
        playbookQuote: '所有商务合同的赔偿条款必须包含责任上限（不超过 12 个月服务费）和间接损失排除条款',
        playbookRef: 'Legal Playbook v3.1 · 第 4.2 节',
        precedents: [
          { contract: 'Zerto MSA 2025', outcome: '采用阶梯式上限（前 12 月 = 服务费 100%，后续 = 50%）' },
          { contract: 'BlueWave SLA 2024', outcome: '客户接受 12 个月服务费上限 + 惩罚性赔偿排除' },
        ],
        confidence: '高（4 项证据）', model: 'Claude Sonnet 4.6',
      },
      {
        id: 'c2', type: '数据保护', risk: 'medium', location: '第 11.4 条 · 第 19 页',
        quote: '任何数据泄露，乙方应在 4 小时内通过书面方式通知甲方',
        deviation: '我司 Playbook 要求 72 小时通知期，4 小时不切实际且容易触发误报',
        suggestion: '建议改为 72 小时（与 GDPR 一致），并将"书面"扩展为"任何可追溯的方式（包括邮件、Slack 受控渠道）"',
        playbookQuote: '数据泄露通知期 = 72 小时，与 GDPR Article 33 对齐',
        playbookRef: 'Legal Playbook v3.1 · 第 5.1 节',
        precedents: [{ contract: 'EuroSoft DPA 2025', outcome: '客户接受 72 小时通知期' }],
        confidence: '中（2 项证据）', model: 'Claude Sonnet 4.6',
      },
      {
        id: 'c3', type: '自动续约', risk: 'low', location: '第 2.3 条 · 第 3 页',
        quote: '本协议自动续约一年，除非任何一方在到期前 30 天书面通知',
        deviation: '我司 Playbook 推荐 60 天通知期以匹配预算审批流程',
        suggestion: '修改通知期为 60 天',
        playbookQuote: '自动续约的退出通知期 ≥ 60 天',
        playbookRef: 'Legal Playbook v3.1 · 第 3.4 节',
        precedents: [], confidence: '高（明确 playbook 偏离）', model: 'Claude Sonnet 4.6',
      },
    ],
    chain: [
      { who: 'AI 法务审查员', note: '已完成条款级审查（3 条偏离）', at: '今天 09:42', done: true },
      { who: '李法务', note: '复核中', at: '今天 10:15', done: false },
      { who: '法务总监 张律师', note: '待审批', at: null, done: false },
      { who: 'BD 总监 王经理', note: '待签字', at: null, done: false },
    ],
  },
  {
    id: 'nda-vendora', title: 'Vendor A NDA', counterparty: 'Vendor A Inc. (供应商)',
    version: 'v1.0 · 2026-04', value: '保密期：永久', line: '业务线：采购',
    risk: 'high', status: 'pending_legal',
    clauses: [{
      id: 'c1', type: '非常规竞业', risk: 'high', location: '第 5.1 条 · 第 4 页',
      quote: '签署方未来 5 年内不得与对方业务领域有重叠的任何公司发生雇佣或顾问关系',
      deviation: '我司 Playbook 不允许 NDA 包含竞业条款，更不允许 5 年这种长周期',
      suggestion: '建议彻底删除第 5.1 条，竞业义务应另行签订独立竞业协议',
      playbookQuote: 'NDA 不得包含竞业条款；竞业义务需独立协议',
      playbookRef: 'Legal Playbook v3.1 · 第 6.2 节',
      precedents: [], confidence: '高', model: 'Claude Sonnet 4.6',
    }],
    chain: [
      { who: 'AI 法务审查员', note: '已完成审查（1 条高风险）', at: '今天 08:30', done: true },
      { who: '王法务', note: '已发起改写沟通', at: '今天 09:15', done: false },
      { who: '法务总监 张律师', note: '待审批', at: null, done: false },
    ],
  },
  {
    id: 'q2-vendor-cmp', title: 'Q2 供应商条款横向对比', counterparty: '5 家供应商汇总',
    version: '对比报告 v1', value: '总合同价值 ¥45M', line: '业务线：采购',
    risk: 'medium', status: 'ai_reviewed', clauses: [],
    chain: [
      { who: 'AI 合同对比员', note: '已生成横向对比报告', at: '昨天 16:00', done: true },
      { who: '采购总监', note: '复核中', at: null, done: false },
    ],
  },
]

const approvals: ApprovalItem[] = [
  { id: '1', kind: 'contract', risk: 'high', title: 'Acme MSA 续约审批', requester: '李法务', target: 'Acme Corp (买方)', reason: '赔偿条款偏离 Playbook', evidence: 'AI 已审：3 条偏离 · Legal Playbook v3.1', sla: 'SLA 4h 内', mine: true },
  { id: '2', kind: 'tool', risk: 'high', title: 'web_search 调用授权', requester: '销售情报员 Agent', target: 'Acme Corp 公司信息抓取', reason: '触发金融行业敏感关键词', evidence: '工具守卫规则 R-082 · 历史误报率 < 2%', sla: 'SLA 1h 内', mine: true },
  { id: '3', kind: 'transformation', risk: 'medium', title: '风险点提取 transformation 批量应用', requester: '王法务', target: '37 份新增合同', reason: '批量任务超过 10 份阈值', evidence: '历史成功率 94% · 单次平均耗时 23s', sla: 'SLA 2h 内', mine: true },
  { id: '4', kind: 'access', risk: 'low', title: 'BlueWave KB 读取权限', requester: '新员工 周明', target: 'BlueWave 客户库（含 PII）', reason: '团队入职流程', evidence: '入职单 #2026-0421 · 主管 王经理已 OK', sla: 'SLA 1d 内', mine: false },
  { id: '5', kind: 'contract', risk: 'medium', title: 'FinChen NDA 审批', requester: '李法务', target: 'FinChen 金融', reason: '仲裁地条款', evidence: 'AI 已审：1 条偏离', sla: 'SLA 8h 内', mine: false },
]

const auditEvents: AuditEvent[] = [
  { id: '1', time: '11:24', date: '今天', kind: 'approve', actor: '法务总监 张律师', system: 'Acme MSA 续约', summary: '批准 Acme Corp MSA v3.2 续约（赔偿条款已修正为 12 个月服务费上限）', evidence: '关联运行：run #4 · 合同审查 case#msa-acme-2026q2 · 偏离 playbook 项已全部解决' },
  { id: '2', time: '11:18', date: '今天', kind: 'modify', actor: '李法务', system: 'Acme MSA 续约', summary: '修改第 8.2 条赔偿条款，采纳 AI 建议（阶梯式上限）', evidence: 'AI 建议引用：Zerto MSA 2025 案例 · Playbook v3.1 第 4.2 节' },
  { id: '3', time: '10:42', date: '今天', kind: 'review', actor: 'AI 法务审查员', system: 'Acme MSA 续约', summary: '完成条款级审查（3 条偏离，1 高 / 1 中 / 1 低）', evidence: '模型：Claude Sonnet 4.6 · 输入：Acme MSA v3.2.pdf 14 页 · 耗时 47s · token 12,830 / 3,210' },
  { id: '4', time: '10:30', date: '今天', kind: 'tool', actor: '销售情报员 Agent', system: 'Acme Corp 账户', summary: '调用 web_search 抓取 Acme 季报，提取上云战略关键句', evidence: '工具守卫批准 #T-2026-114 · 数据驻留：中国大陆' },
  { id: '5', time: '09:15', date: '今天', kind: 'agent', actor: '法务审查员 Agent', system: 'Vendor A NDA', summary: '识别 NDA 第 5.1 条非常规竞业条款（5 年），自动发起改写沟通邮件草稿', evidence: 'Playbook 规则：NDA 禁止竞业条款 · 1 次工具调用：draft_email_template' },
  { id: '6', time: '08:30', date: '今天', kind: 'review', actor: 'AI 法务审查员', system: 'Vendor A NDA', summary: '完成审查（1 条高风险）', evidence: '模型：Claude Sonnet 4.6 · 输入：vendor-a-nda-v1.pdf 4 页 · 耗时 18s' },
  { id: '7', time: '16:00', date: '昨天', kind: 'review', actor: 'AI 合同对比员', system: 'Q2 供应商对比', summary: '生成 5 家供应商横向对比报告，识别 3 处显著条款差异', evidence: '输入：5 份合同 · 输出 page#vendor-comparison-q2 · 耗时 2m 14s' },
  { id: '8', time: '15:42', date: '昨天', kind: 'access', actor: '周明', system: 'BlueWave 客户库', summary: '请求 BlueWave 客户库读取权限', evidence: '审批单：access #A-2026-0419 · 主管已批准' },
  { id: '9', time: '14:20', date: '昨天', kind: 'reject', actor: '王法务', system: 'FinChen NDA v0.9', summary: '驳回 FinChen NDA v0.9，要求重新修订仲裁地条款', evidence: 'AI 已审：3 条偏离 · 驳回理由：仲裁地不能为对方注册地' },
]

const queue: QueueItem[] = [
  { id: 'msa-acme-2026q2', title: 'Acme Corp - MSA 续约（赔偿条款异常）', type: '合同审查', owner: '李法务', eta: '今天', risk: 'high', status: 'ai_reviewed' },
  { id: 'nda-vendora', title: 'Vendor A NDA - 非常规竞业条款', type: '合同审查', owner: '王法务', eta: '今天', risk: 'high', status: 'pending_legal' },
  { id: 'signal-acme-jd', title: 'Acme 招了新 CTO，10 月 14 日', type: '情报信号', owner: '张销售', eta: '6 小时前', risk: 'low', status: 'signal' },
  { id: 'q2-vendor-cmp', title: 'Q2 供应商条款横向对比', type: '合同对比', owner: '李法务', eta: '昨天', risk: 'medium', status: 'ai_reviewed' },
  { id: 'msa-bayer-renew', title: 'Bayer MSA - 自动续约条款偏离 playbook', type: '合同审查', owner: '王法务', eta: '昨天', risk: 'medium', status: 'ai_reviewed' },
  { id: 'signal-zerto-pr', title: 'Zerto 发布与我们竞品的新版本', type: '情报信号', owner: '张销售', eta: '昨天', risk: 'low', status: 'signal' },
  { id: 'nda-finchen', title: 'FinChen NDA - 仲裁地条款', type: '合同审查', owner: '李法务', eta: '前天', risk: 'low', status: 'approved' },
]

const recentEvidence: Evidence[] = [
  { id: 'e1', quote: '本协议双方因履行本协议发生的争议，应当先行协商解决', source: 'Acme MSA · 第 8.2 条 · 第 14 页', age: '12 分钟前', kind: 'source' },
  { id: 'e2', quote: '我司标准合同要求对方承担因数据泄露产生的全部直接和间接损失', source: 'Legal Playbook · 数据保护条款 v3.1', age: '今天 09:42', kind: 'playbook' },
  { id: 'e3', quote: '类似案件 2025-06 与 Zerto 谈判，最终采用阶梯式赔偿上限', source: '历史合同 · Zerto MSA 2025', age: '今天 09:12', kind: 'precedent' },
  { id: 'e4', quote: 'Acme 在 LinkedIn 上招聘 Privacy Counsel，1 个职位', source: 'LinkedIn 信号 · 10 月 14 日', age: '6 小时前', kind: 'source' },
]

export const demoAccounts: Account[] = demoEnabled ? accounts : [emptyAccount]
export const demoCases: ReviewCase[] = demoEnabled ? cases : [emptyCase]
export const demoApprovals: ApprovalItem[] = demoEnabled ? approvals : []
export const demoAuditEvents: AuditEvent[] = demoEnabled ? auditEvents : []
export const demoQueue: QueueItem[] = demoEnabled ? queue : []
export const demoRecentEvidence: Evidence[] = demoEnabled ? recentEvidence : []
export const demoEmptyClause: Clause = {
  id: 'empty', type: '—', risk: 'low', location: '—', quote: '—', deviation: '—', suggestion: '—',
  playbookQuote: '—', playbookRef: '—', precedents: [], confidence: '—', model: '—',
}
