# AIWorker 全站页面设计统一与分批优化设计

- 日期：2026-12-04
- 状态：待用户复核
- 设计基线：`aiworker-ui/DESIGN.md`
- 适用范围：AIWorker Web 前端的全部路由页面、共享导航壳和通用交互组件

## 1. 背景与问题

对话工作台已按 `DESIGN.md` 完成首轮样板改造，统一了阅读宽度、侧栏折叠、消息气泡、输入区、任务监视器和主题 token。但其他页面仍由多个历史阶段叠加形成，存在以下问题：

1. 页面壳、标题区、卡片、表单、表格、空状态、加载态和弹层存在多套近似实现。
2. 设置与安全布局复制了相同的容器、高度和滚动规则，后续修改容易漂移。
3. 部分页面使用独立 `btn-*`、`form-*`、`modal-overlay` 等类名，没有完全复用共享 token。
4. 相同语义的控件高度、圆角、间距、焦点态和状态色不一致。
5. 工作流画布、运行工作台、渠道授权、模型密钥和安全权限属于高风险区域，不能与基础样式改造混在一次大提交中。

本设计目标不是重写全部 Vue 文件，而是先建立可复用的页面契约，再按业务域逐批迁移，使全站视觉与交互一致，同时控制回归风险。

## 2. 目标

1. 全部路由页面遵循同一套安静工作台视觉语言。
2. 页面标题、主操作、内容宽度、区块间距和状态表达形成稳定层级。
3. 共享布局和通用状态优先复用，减少重复 CSS 与重复组件。
4. 浅色、深色、桌面、窄屏和键盘操作达到一致体验。
5. 每批改造可独立测试、独立验收、独立回退。
6. 保持现有业务逻辑、接口、权限、路由结构和数据流不变。

## 3. 非目标

1. 不修改后端 API、数据库、业务规则或权限模型。
2. 不新增 UI 框架，不替换 Vue 3、TypeScript、Element Plus 或 Vue I18n。
3. 不调整现有路由路径和页面名称。
4. 不重写对话工作台，只将其作为回归样板。
5. 不为所有页面强制创建通用 DataTable；表格继续使用 Element Plus，通过共享类和局部组件统一外观。
6. 不在本轮处理与页面视觉无关的性能重构、依赖升级或代码格式清理。

## 4. 页面范围

以 `aiworker-ui/src/router/index.ts` 为路由总表，覆盖：

1. 入口与壳层：Login、Forbidden、Enterprise、Onboarding、MainLayout。
2. 核心工作台：ChatConsole、Dashboard、Agents、AgentCreateWizard、AgentContext、Teams、TaskBoard、RunWorkbench、需求与通知。
3. 知识域：Wiki、Memory、Docs。
4. 连接域：Channels、Skills、技能模板、SOP、内容日历、插件。
5. 配置域：模型及图像/TTS/STT/音乐/视频/3D、工作区、成员、账号、上下文、调度、工作流、数据源、MCP、工具、代理、本地工具、ACP、用量、开关、代码项目、关于。
6. 安全域：工具防护、文件防护、审计、自动授权、Activity、Sessions、Account。

隐藏菜单但路由仍保留的页面不主动改版；共享样式调整后需确认其没有可见回归。

## 5. 设计原则

沿用 `DESIGN.md`：

1. 安静工作台：内容优先，品牌蓝只用于选中、主操作、链接和关键焦点。
2. 稳定几何：相同语义使用相同尺寸、间距、圆角与图标尺寸。
3. 克制层级：静态卡片优先边框，不叠加强阴影、粗边框和渐变。
4. 可访问性默认开启：可见焦点、可读名称、足够对比度，状态不能只靠颜色。
5. 主题 token 唯一来源：颜色、字体、阴影、圆角统一读取 `src/assets/main.css`。
6. 响应式优先：窄屏使用抽屉或单列，不把桌面三栏硬压缩。
7. 保留运行语义：折叠、筛选和视觉状态不得改变任务状态、轮询、权限或数据加载。

## 6. 现状与目标架构

### 6.1 共享页面壳

当前 `main.css` 已定义 `.mc-page-shell`、`.mc-page-frame`、`.mc-page-inner`、`.mc-page-header` 等基础类，但设置与安全布局仍复制容器和滚动规则。

目标：

1. 保留 `.mc-page-shell/.mc-page-frame/.mc-page-inner` 作为全站页面壳基础。
2. 在 `main.css` 增加语义化变体：
   - `.mc-workspace-shell`：设置、安全等局部滚动工作区。
   - `.mc-reading-shell`：Wiki、Memory、Docs 等阅读型内容。
   - `.mc-management-shell`：列表、表格、筛选和批量操作。
   - `.mc-canvas-shell`：工作流与运行工作台，保持全屏和 fixed 语义。
3. 设置与安全布局改为复用共享类，删除重复高度、padding 和滚动规则。
4. 不向 `.mc-page-inner` 添加 z-index、transform、filter 或 backdrop-filter，避免破坏页面内 fixed 弹层和全屏画布。

### 6.2 共享视觉契约

在 `main.css` 中集中补齐以下类，不创建新的全局主题系统：

1. 页面标题：kicker、title、description、操作区。
2. 按钮：primary、secondary、danger、ghost、icon，以及 hover/active/focus/disabled。
3. 表单：form section、field label、help text、error text、操作栏。
4. 卡片：section card、toolbar、header、body、footer。
5. 表格：toolbar、filter bar、table container、cell actions、pagination。
6. 状态：empty、loading skeleton、error、offline、forbidden。
7. 弹层：复用 `AiworkerDrawer`、`McConfirmHost/useConfirm`、`McToast`、`McTooltip`、`DropdownMenu`。

### 6.3 通用 Vue 组件

只新增重复度高、边界清晰的组件：

1. `McPageHeader.vue`：标题、说明、kicker、主操作和响应式排列。
2. `McStateView.vue`：empty、loading、error 三种展示状态。
3. `McFormSection.vue`：表单分区标题、说明、内容插槽和操作区。
4. `McSectionCard.vue`：带标题、工具栏、内容区和折叠语义的卡片外壳。

暂不新增通用 Button、Input、Select 或 DataTable 包装层。Element Plus 控件继续直接使用，由共享 CSS 和主题 token 统一外观，避免破坏其插槽、事件和表单能力。

### 6.4 页面 archetype

| 类型 | 代表页面 | 目标结构 |
| --- | --- | --- |
| 壳层 | MainLayout、Settings/Layout、Security/Layout | 统一高度、局部滚动、侧栏与内容区边界 |
| 列表管理 | Agents、Teams、Channels、Skills、Members | 标题 + 工具栏 + 筛选 + 列表/表格 + 分页 + 空态 |
| 表单配置 | Models、Datasources、MCP、ACP、Account | 标题 + 分区表单 + 帮助信息 + 固定或内联操作栏 |
| 阅读浏览 | Wiki、Memory、Docs | 960px 阅读轴、目录/筛选侧栏、长内容响应式 |
| 仪表盘 | Dashboard | 关键指标、状态分区、运营操作，统一卡片与状态色 |
| 画布运行 | Workflows、RunWorkbench | 保留全屏画布，仅统一外围工具栏、状态与浮层 |
| 入口工具 | Login、Forbidden、Enterprise、Onboarding | 统一品牌、标题、表单、错误和窄屏布局 |

## 7. 五批实施顺序

### Batch 1：设计基础与共享壳层

范围：

1. 扩展 `DESIGN.md`，补充页面 archetype、状态规范和组件使用规则。
2. 扩展 `main.css` 的页面壳、标题、按钮、表单、卡片、表格、状态和弹层类。
3. 新增 `McPageHeader`、`McStateView`、`McFormSection`、`McSectionCard`。
4. 统一 Settings/Layout 与 Security/Layout 的容器和滚动规则。
5. 选取 Dashboard、Agents、Wiki 各一个页面作为首批迁移样板。

验收：

1. 共享组件具备 Vitest 单元测试。
2. 浅色、深色、1440、1024、390 宽度无溢出和双重滚动。
3. 键盘焦点清晰，图标按钮有可读名称。
4. 工作流全屏 fixed 语义不受影响。

### Batch 2：设置与安全域

范围：

1. 设置域全部页面：模型、工作区、成员、账号、上下文、调度、工作流配置、数据源、MCP、工具、代理、本地工具、ACP、用量、开关、代码项目、关于。
2. 安全域全部页面：工具防护、文件防护、审计、自动授权、Activity、Sessions、Account。
3. 统一表单分区、表格工具栏、危险操作、确认框、抽屉和权限状态。

验收：

1. 保存、取消、删除、撤销授权等关键路径不变。
2. 危险操作有明确确认和错误反馈。
3. 密钥、OAuth、权限相关页面不出现视觉层叠遮挡。
4. 长表单在窄屏可完整滚动，操作按钮不被键盘遮挡。

### Batch 3：核心管理域

范围：

1. Dashboard、Agents、AgentCreateWizard、AgentContext、Teams、TaskBoard、需求与通知。
2. 统一员工卡、团队卡、任务卡、指标卡、筛选器和空状态。
3. 保留工作区切换、轮询、实时状态和 keepAlive 行为。

验收：

1. 工作区切换后数据和权限正确。
2. 实时运行状态、筛选和分页行为不变。
3. 对话页作为样板无回归。
4. 空数据、加载中、失败和禁用状态均可复现。

### Batch 4：知识与连接域

范围：

1. Wiki、Memory、Docs。
2. Channels、Skills、技能模板、SOP、内容日历、插件。
3. 统一阅读宽度、目录、卡片、表单、导入弹层和渠道状态。

验收：

1. 路由恢复、轮询停止和长内容滚动正常。
2. 渠道授权、技能导入和安装预检流程不变。
3. 图片、代码块、表格和长链接在窄屏可读。
4. 空态与加载态不造成布局跳动。

### Batch 5：高风险收尾

范围：

1. Workflows、RunWorkbench、模型配置、渠道授权、全屏画布和相关弹层。
2. 统一外围工具栏、运行状态、错误提示和浮层，不改变画布内部节点结构。
3. 对前四批遗留页面做最终视觉扫描。

验收：

1. 发布、恢复、取消、重试和运行跳转行为不变。
2. 全屏画布仍覆盖视口，fixed 弹层不被页面壳裁剪。
3. 模型密钥不泄露，渠道 OAuth 回调正常。
4. 全路由 smoke checklist 完成。

## 8. 迁移规则

1. 每批先写共享契约测试，再迁移页面。
2. 优先修改共享类和布局，再修改页面局部样式。
3. 不新增硬编码品牌色、语义色、字体、阴影和圆角。
4. 不使用全局选择器覆盖历史类名，不通过 `!important` 掩盖冲突。
5. 页面局部样式只保留真正独特的布局，不复制共享组件能力。
6. 图标按钮必须有 `aria-label` 或 `title`，折叠按钮维护 `aria-expanded` 和 `aria-controls`。
7. 折叠箭头统一位于标题行最右侧。
8. 所有状态反馈必须包含明确业务对象和可执行信息，不能只显示颜色。
9. 每批结束运行前端测试、ESLint、TypeScript 检查和生产构建。
10. 保留当前未提交的对话页与 PPT 相关改动，不覆盖、不混入无关文件。

## 9. 响应式、主题与可访问性

1. `>=1200px`：完整工作台布局，阅读内容最大 960px，表单详情可用 1120px。
2. `768–1199px`：侧栏或任务监视器按内容折叠，主内容保持可读。
3. `<768px`：侧栏和任务监视器使用抽屉，页面单列，操作区可换行。
4. 所有页面同时验证浅色和深色，不通过固定白字、黑底或图片反相实现主题。
5. 所有可交互元素具备 `:focus-visible`，不得直接移除焦点环。
6. 状态不能只靠颜色表达，必须配合图标、文字或形状。
7. 禁用态不触发 hover 抬升，透明度不超过 0.5。

## 10. 测试与验收策略

### 10.1 自动化测试

1. Vitest：共享组件行为、折叠状态、空/加载/错误状态、表单分区插槽。
2. 源码契约测试：页面壳类名、token 使用、折叠箭头位置、焦点态和响应式规则。
3. TypeScript：新增组件和修改页面不得引入类型错误。
4. ESLint：不得新增 error，既有 warning 单独记录。
5. Vite production build：每批至少完成一次完整构建。

### 10.2 浏览器验收

每批覆盖：

1. 浅色与深色。
2. 1440、1024、390 三种宽度。
3. 正常、加载、空数据、错误、禁用五种状态。
4. Tab 键遍历、焦点环、Esc 关闭抽屉/弹窗。
5. 关键业务路径和危险操作确认。

真实登录态下的整页验收优先使用运行中的 AIWorker。若当前浏览器无法完成登录，则使用真实组件搭建临时验收页验证布局与交互，并明确记录“登录后整页验收待完成”，不得宣称全站验收完成。

### 10.3 交付证据

每批交付需包含：

1. 修改文件清单和页面覆盖清单。
2. 测试命令、退出码和通过数量。
3. 浏览器截图或结构检查结果。
4. 未验证项和环境限制。
5. 回退方式：按批次保留独立 diff，不混合无关改动。

## 11. 风险与控制

| 风险 | 控制方式 |
| --- | --- |
| 共享样式影响大量页面 | 分批发布，先迁移样板页面，运行全量测试 |
| 页面壳破坏 fixed 弹层或全屏画布 | 不添加 z-index/transform/filter，专项验收工作台 |
| 设置与安全表单行为变化 | 只改结构样式，不改事件、校验和提交逻辑 |
| 实时轮询或 keepAlive 被破坏 | 核心域专项回归对话页、员工页和运行工作台 |
| 渠道密钥或 OAuth 被遮挡 | 高风险域放到最后，真机/真实浏览器验收 |
| 主题 token 遗漏 | 源码扫描硬编码颜色，ESLint 与视觉检查双保险 |
| 批次过大难以回退 | 每批独立 diff，不混合后端和无关前端文件 |

## 12. 完成定义

全部完成需满足：

1. 五批页面均完成迁移并在覆盖清单中登记。
2. `DESIGN.md` 与实现一致，无冲突规则。
3. 共享组件和页面契约测试通过。
4. ESLint 无新增 error，TypeScript 检查和生产构建通过。
5. 浅色、深色、桌面、窄屏和键盘焦点检查完成。
6. 工作流画布、运行工作台、渠道授权、模型配置和安全权限专项验收完成。
7. 真实登录态整页验收完成，或剩余限制由用户明确确认。
