<template>
  <div class="mc-page-shell">
    <div class="mc-page-frame">
      <div class="mc-page-inner agents-page">
        <McPageHeader
          :kicker="t('agents.kicker')"
          :title="t('agents.title')"
          :description="t('agents.desc')"
        >
          <template #actions>
            <!-- Roster / Live view switch — one team, two states. Admin only.
                 Sits on the header line, level with the New Employee button. -->
            <div v-if="isAdminRole" class="view-switch">
              <button
                class="view-seg"
                :class="{ 'is-active': view === 'roster' }"
                @click="setView('roster')"
              >{{ t('agents.views.roster') }}</button>
              <button
                class="view-seg"
                :class="{ 'is-active': view === 'live' }"
                @click="setView('live')"
              >
                <span v-if="liveRunning > 0" class="seg-pulse"></span>
                {{ t('agents.views.live') }}
                <span
                  v-if="liveRunning > 0"
                  class="seg-count"
                  :class="{ warn: liveStuck > 0 }"
                >{{ liveRunning }}</span>
              </button>
              <button
                class="view-seg"
                :class="{ 'is-active': view === 'plans' }"
                @click="setView('plans')"
              >{{ t('agents.views.plans') }}</button>
            </div>
            <button v-if="isAdminRole" class="mc-btn mc-btn--secondary" @click="goCreateWizard">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M12 3l1.9 4.6L18.5 9.5l-4.6 1.9L12 16l-1.9-4.6L5.5 9.5l4.6-1.9z"/>
              </svg>
              {{ t('agents.wizard.entry') }}
            </button>
            <button v-if="isAdminRole" class="mc-btn mc-btn--primary" @click="openCreateModal">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>
              </svg>
              {{ t('agents.newAgent') }}
            </button>
          </template>
        </McPageHeader>

        <!-- Roster: the team -->
        <template v-if="view === 'roster'">
        <div class="agents-toolbar mc-surface-card">
          <!-- 工作区全貌筛选：替代导航区的工作区切换。选具体工作区时同步
               切换全局上下文（对话/仪表盘等页随当前工作区取数）。 -->
          <div class="ws-filter-bar">
            <span class="ws-filter-bar__label">
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <rect x="2" y="7" width="20" height="14" rx="2" ry="2"/>
                <path d="M16 21V5a2 2 0 0 0-2-2h-4a2 2 0 0 0-2 2v16"/>
              </svg>
              {{ t('nav.workspace') }}
            </span>
            <div class="ws-filter-bar__select">
              <select v-model="workspaceFilter" @change="onWorkspaceFilterChange(workspaceFilter)">
                <option v-for="opt in workspaceFilterOptions" :key="opt.value" :value="opt.value">
                  {{ opt.label }}
                </option>
              </select>
              <svg class="ws-filter-bar__arrow" width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polyline points="6 9 12 15 18 9"/></svg>
            </div>
          </div>
          <div class="filter-bar">
            <div class="search-box">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/>
              </svg>
              <input v-model="searchText" :placeholder="t('agents.search')" class="search-input" />
            </div>
            <div class="filter-tabs">
              <button v-for="tab in filterTabs" :key="tab.value" class="filter-tab"
                :class="{ active: activeFilter === tab.value }" @click="activeFilter = tab.value">
                {{ t(tab.key) }}
              </button>
            </div>
          </div>
          <!-- Tag filter (#146): orthogonal to the type/status tabs; click to
               toggle, multi-select narrows by intersection (AND). -->
          <div v-if="availableTags.length || activeTags.length" class="tag-filter-bar">
            <span class="tag-filter-bar__label">{{ t('agents.tagFilter.label') }}</span>
            <button v-for="tag in visibleTags" :key="tag" class="tag-filter-chip"
              :class="{ active: activeTags.includes(tag) }" @click="toggleTag(tag)">
              {{ tag }}
            </button>
            <input v-if="hasMoreTags" v-model="tagSearch" class="tag-filter-search"
              :placeholder="t('agents.tagFilter.search')" />
            <span v-if="tagSearch && !visibleTags.length" class="tag-filter-bar__empty">
              {{ t('agents.tagFilter.noMatch') }}
            </span>
            <button v-if="activeTags.length" class="tag-filter-clear" @click="clearTagFilter">
              {{ t('agents.tagFilter.clear') }}
            </button>
          </div>
        </div>

        <!-- Agent card grid -->
        <div class="agent-grid" v-if="filteredAgents.length > 0">
          <div
            v-for="agent in filteredAgents"
            :key="agent.id"
            class="agent-card mc-surface-card"
            :class="{
              'agent-card--disabled': !agent.enabled,
              'agent-card--menu-open': menuOpenId === agent.id,
            }"
          >
            <!-- 横幅：卡通头像 + 身份 + 在线状态；右上角对话与更多操作 -->
            <div class="agent-card__banner">
              <div class="agent-card__portrait">
                <AgentAvatar
                  :icon="agent.icon"
                  :seed="agent.id"
                  :role="agentCartoonRole(agent)"
                  :alt="agent.name"
                />
              </div>
              <div class="agent-card__identity">
                <h3 class="agent-card__name" :title="agent.name">{{ agent.name }}</h3>
                <p class="agent-card__tagline" :title="agentTagline(agent)">
                  {{ agentTagline(agent) || t('agents.messages.noTagline') }}
                </p>
                <div class="agent-card__meta">
                  <span class="agent-card__status" :class="{ 'is-online': agent.enabled }">
                    <span class="agent-card__status-dot"></span>
                    {{ agent.enabled ? t('agents.card.online') : t('agents.card.offline') }}
                  </span>
                  <!-- 工作区全貌徽标：仅「全部工作区」视图显示 -->
                  <span
                    v-if="agentWorkspaceName(agent) && workspaceFilter === 'all'"
                    class="agent-card__workspace"
                    :title="agentWorkspaceName(agent)"
                  >
                    <svg width="10" height="10" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                      <rect x="2" y="7" width="20" height="14" rx="2" ry="2"/>
                      <path d="M16 21V5a2 2 0 0 0-2-2h-4a2 2 0 0 0-2 2v16"/>
                    </svg>
                    {{ agentWorkspaceName(agent) }}
                  </span>
                </div>
              </div>
              <button
                class="agent-card__chat"
                :title="t('agents.actions.chat')"
                :aria-label="t('agents.actions.chat')"
                @click.stop="goToChat(agent)"
              >
                <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/>
                </svg>
              </button>
            </div>

            <!-- 更多操作 -->
            <div class="agent-card__menu">
              <button
                class="agent-card__menu-btn"
                :title="t('agents.card.more')"
                :aria-label="t('agents.card.more')"
                @click.stop="toggleCardMenu(agent)"
              >
                <svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor">
                  <circle cx="5" cy="12" r="1.8"/><circle cx="12" cy="12" r="1.8"/><circle cx="19" cy="12" r="1.8"/>
                </svg>
              </button>
              <div v-if="menuOpenId === agent.id" class="agent-card__menu-pop" @click.stop>
                <button class="agent-card__menu-item" @click="runCardMenuAction(agent, 'context')">
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><polyline points="14 2 14 8 20 8"/>
                  </svg>
                  {{ t('agents.tabs.context') }}
                </button>
                <button class="agent-card__menu-item" @click="runCardMenuAction(agent, 'edit')">
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <path d="M11 4H4a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7"/>
                    <path d="M18.5 2.5a2.121 2.121 0 0 1 3 3L12 15l-4 1 1-4 9.5-9.5z"/>
                  </svg>
                  {{ t('agents.actions.edit') }}
                </button>
                <button class="agent-card__menu-item" @click="runCardMenuAction(agent, 'toggle')">
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <circle cx="12" cy="12" r="9"/><path d="M8 12l3 3 5-6"/>
                  </svg>
                  {{ agent.enabled ? t('agents.card.disable') : t('agents.card.enable') }}
                </button>
                <button class="agent-card__menu-item is-danger" @click="runCardMenuAction(agent, 'delete')">
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <polyline points="3 6 5 6 21 6"/>
                    <path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2"/>
                  </svg>
                  {{ t('agents.actions.delete') }}
                </button>
              </div>
            </div>

            <!-- 底部：左侧资料入口，右侧一句简介；标签在下一行 -->
            <div class="agent-card__footer">
              <button
                type="button"
                class="agent-card__docs"
                :title="t('agents.tabs.context')"
                @click.stop.prevent="goToAgentContextFor(agent)"
              >
                <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/>
                  <polyline points="14 2 14 8 20 8"/>
                  <line x1="8" y1="13" x2="16" y2="13"/>
                  <line x1="8" y1="17" x2="13" y2="17"/>
                </svg>
                <span class="agent-card__docs-count">{{ agent.contextFileCount ?? 0 }}</span>
                <span class="agent-card__docs-label">{{ t('agents.card.docs') }}</span>
              </button>
              <p
                class="agent-card__desc"
                :title="agent.description || agentTagline(agent) || t('agents.messages.noDescription')"
              >
                {{ agent.description || agentTagline(agent) || t('agents.messages.noDescription') }}
              </p>
            </div>

            <div v-if="agentTags(agent).length" class="agent-card__tags">
              <span v-for="tag in agentTags(agent)" :key="tag" class="agent-card__tag"
                :class="{ active: activeTags.includes(tag) }" @click="toggleTag(tag)">
                {{ tag }}
              </span>
            </div>
          </div>
        </div>

        <!-- Empty state -->
        <div v-else class="empty-state mc-surface-card">
          <h3>{{ t('agents.emptyTitle') }}</h3>
          <p>{{ t('agents.emptyDesc') }}</p>
          <button v-if="isAdminRole" class="mc-btn mc-btn--primary" @click="openCreateModal">{{ t('agents.newAgent') }}</button>
        </div>
        </template>

        <!-- Live: what the team is doing right now -->
        <LivePanel v-else-if="view === 'live'" />

        <!-- Plans: the team's plans as a step board -->
        <PlanBoard v-else-if="view === 'plans'" />
      </div>
    </div>
    

    <!-- Template Selector Modal -->
    <div v-if="showTemplateSelector" class="modal-overlay">
      <div class="modal template-modal">
        <div class="modal-header">
          <h2>{{ t('agents.templates.title') }}</h2>
          <button class="modal-close" @click="showTemplateSelector = false">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>
            </svg>
          </button>
        </div>
        <div class="modal-body">
          <p class="template-desc">{{ t('agents.templates.desc') }}</p>
          <div class="template-grid">
            <div
              v-for="tpl in templates"
              :key="tpl.id"
              class="template-card mc-surface-card"
              :class="{ applying: applyingTemplate }"
              @click="!applyingTemplate && applyTemplate(tpl.id)"
            >
              <div class="template-icon">
                <AgentAvatar
                  :icon="templateAvatarIcon(tpl)"
                  :seed="tpl.id"
                  :role="templateAvatarRole(tpl)"
                  :alt="templateDisplayName(tpl)"
                />
              </div>
              <div class="template-info">
                <h4 class="template-name">{{ $i18n.locale === 'zh-CN' && tpl.nameZh ? tpl.nameZh : tpl.name }}</h4>
                <p class="template-detail">{{ $i18n.locale === 'zh-CN' && tpl.descriptionZh ? tpl.descriptionZh : tpl.description }}</p>
              </div>
              <div class="template-tags">
                <span v-for="tag in (tpl.tags || '').split(',').filter(Boolean)" :key="tag" class="tag-chip">{{ tag.trim() }}</span>
              </div>
            </div>
          </div>
        </div>
        <div class="modal-footer">
          <button class="mc-btn mc-btn--secondary" @click="openBlankCreateModal">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>
            </svg>
            {{ t('agents.templates.skip') }}
          </button>
        </div>
      </div>
    </div>

    <!-- Create/Edit Modal -->
    <div v-if="showModal" class="modal-overlay">
      <div class="modal">
        <div class="modal-header">
          <h2>{{ editingAgent ? t('agents.modal.editTitle') : t('agents.modal.newTitle') }}</h2>
          <button class="modal-close" @click="closeModal">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>
            </svg>
          </button>
        </div>
        <div class="modal-body">
          <!-- Tab Bar -->
          <div class="modal-tabs">
            <button class="modal-tab" :class="{ active: modalTab === 'basic' }" @click="modalTab = 'basic'">
              {{ t('agents.tabs.basic', 'Basic') }}
            </button>
            <button v-if="editingAgent" class="modal-tab" :class="{ active: modalTab === 'skills' }" @click="modalTab = 'skills'">
              {{ t('agents.tabs.skills', 'Skills') }}
              <!-- Issue #184: when the disable flag is on, suppress the
                   stale-pick count badge and show an "off" state instead —
                   the count would otherwise contradict the disable toggle
                   visible in the tab content. -->
              <span v-if="form.skillsDisabled" class="tab-badge tab-badge--off">{{ t('agents.binding.disableAllSkillsBadge') }}</span>
              <span v-else-if="selectedSkillIds.length" class="tab-badge">{{ selectedSkillIds.length }}</span>
            </button>
            <button v-if="editingAgent" class="modal-tab" :class="{ active: modalTab === 'tools' }" @click="modalTab = 'tools'">
              {{ t('agents.tabs.tools', 'Tools') }}
              <span v-if="form.toolsDisabled" class="tab-badge tab-badge--off">{{ t('agents.binding.disableAllToolsBadge') }}</span>
              <span v-else-if="selectedToolNames.length" class="tab-badge">{{ selectedToolNames.length }}</span>
            </button>
            <button v-if="editingAgent" class="modal-tab" :class="{ active: modalTab === 'mcp' }" @click="modalTab = 'mcp'">
              {{ t('agents.tabs.mcp', 'MCP') }}
              <span v-if="selectedMcpServerCount" class="tab-badge">{{ selectedMcpServerCount }}</span>
            </button>
            <button v-if="editingAgent && isAdminRole" class="modal-tab" :class="{ active: modalTab === 'providers' }" @click="modalTab = 'providers'">
              {{ t('agents.tabs.providers', 'Providers') }}
              <span v-if="selectedProviderPrefs.length" class="tab-badge">{{ selectedProviderPrefs.length }}</span>
            </button>
            <button v-if="editingAgent" class="modal-tab" :class="{ active: modalTab === 'wiki' }" @click="modalTab = 'wiki'">
              {{ t('agents.tabs.wiki', 'Wiki') }}
              <span v-if="form.wikiDisabled" class="tab-badge tab-badge--off">{{ t('agents.binding.disableAllWikiBadge') }}</span>
              <span v-else-if="selectedKbIds.length" class="tab-badge">{{ selectedKbIds.length }}</span>
            </button>
          </div>

          <!-- Basic Tab -->
          <div v-if="modalTab === 'basic'" class="form-grid">
            <div class="form-group">
              <label class="form-label">{{ t('agents.fields.name') }} *</label>
              <input v-model="form.name" class="form-input" :placeholder="t('agents.placeholders.name')" />
            </div>
            <div class="form-group" style="grid-column: 1 / -1">
              <label class="form-label">{{ t('agents.fields.avatar') }}</label>
              <div class="avatar-group">
                <span class="avatar-group__label">{{ t('agents.avatar.builtin') }}</span>
                <div class="avatar-picker">
                  <button
                    v-for="preset in builtinAvatarPresets"
                    :key="preset.value"
                    type="button"
                    class="avatar-option"
                    :class="{ active: form.icon === preset.value }"
                    :title="preset.labelKey ? t(preset.labelKey) : preset.label"
                    @click="form.icon = preset.value"
                  >
                    <img :src="preset.src" alt="" />
                    <span>{{ preset.labelKey ? t(preset.labelKey) : preset.label }}</span>
                  </button>
                  <button
                    v-if="customAvatarSrc"
                    type="button"
                    class="avatar-option"
                    :class="{ active: form.icon === customAvatarSrc }"
                    :title="t('agents.avatar.custom')"
                    @click="form.icon = customAvatarSrc"
                  >
                    <img :src="customAvatarSrc" alt="" />
                    <span>{{ t('agents.avatar.custom') }}</span>
                  </button>
                  <button
                    type="button"
                    class="avatar-option avatar-option--upload"
                    :class="{ 'is-uploading': avatarUploading }"
                    :disabled="avatarUploading"
                    :title="t('agents.avatar.uploadHint')"
                    @click="pickAvatarFile"
                  >
                    <span class="avatar-option__auto-icon">{{ avatarUploading ? '…' : '＋' }}</span>
                    <span>{{ avatarUploading ? t('agents.avatar.uploading') : t('agents.avatar.upload') }}</span>
                  </button>
                  <button
                    type="button"
                    class="avatar-option avatar-option--auto"
                    :class="{ active: !isAgentAvatarIcon(form.icon) && !customAvatarSrc }"
                    :title="t('agents.avatar.autoHint')"
                    @click="form.icon = ''"
                  >
                    <span class="avatar-option__auto-icon">A</span>
                    <span>{{ t('agents.avatar.auto') }}</span>
                  </button>
                </div>
                <input
                  ref="avatarFileInput"
                  type="file"
                  accept="image/png,image/jpeg,image/webp,image/gif"
                  class="visually-hidden"
                  @change="onAvatarFilePicked"
                />
              </div>
              <div class="avatar-group">
                <span class="avatar-group__label">{{ t('agents.avatar.openpeeps') }}</span>
                <div class="avatar-picker">
                  <button
                    v-for="preset in openpeepsAvatarPresets"
                    :key="preset.value"
                    type="button"
                    class="avatar-option"
                    :class="{ active: form.icon === preset.value }"
                    :title="preset.label"
                    @click="form.icon = preset.value"
                  >
                    <img :src="preset.src" alt="" />
                    <span>{{ preset.label }}</span>
                  </button>
                </div>
              </div>
              <p class="form-hint">{{ t('agents.avatar.hint') }}</p>
            </div>
            <div class="form-group">
              <label class="form-label">{{ t('agents.fields.type') }}</label>
              <select v-model="form.agentType" class="form-input">
                <option value="react">{{ t('agents.types.react') }}</option>
                <option value="plan_execute">{{ t('agents.types.planExecute') }}</option>
              </select>
            </div>
            <div class="form-group">
              <label class="form-label">{{ t('agents.fields.maxIterations') }}</label>
              <input v-model.number="form.maxIterations" type="number" min="1" max="50" class="form-input" />
            </div>
            <!-- RFC-03 Lane G1: per-Agent model override. Empty value falls
                 back to the global default in ModelConfigService.resolveModel.
                 Admin-only — ordinary accounts must not see model configuration. -->
            <div v-if="isAdminRole" class="form-group">
              <label class="form-label">{{ t('agents.fields.modelName') }}</label>
              <select v-model="form.modelName" class="form-input">
                <option value="">{{ t('agents.fields.modelGlobalDefault') }}</option>
                <option v-for="m in availableModels" :key="m.id" :value="m.modelName">
                  {{ m.name }} ({{ m.provider }}/{{ m.modelName }})
                </option>
              </select>
              <p class="form-hint">{{ t('agents.fields.modelHint') }}</p>
            </div>
            <div class="form-group">
              <label class="form-label">{{ t('agents.fields.defaultThinkingLevel') }}</label>
              <select v-model="form.defaultThinkingLevel" class="form-input">
                <option :value="null">{{ t('agents.thinkingLevels.auto') }}</option>
                <option value="off">{{ t('agents.thinkingLevels.off') }}</option>
                <option value="low">{{ t('agents.thinkingLevels.low') }}</option>
                <option value="medium">{{ t('agents.thinkingLevels.medium') }}</option>
                <option value="high">{{ t('agents.thinkingLevels.high') }}</option>
                <option value="max">{{ t('agents.thinkingLevels.max') }}</option>
              </select>
            </div>
            <div class="form-group full-width">
              <label class="form-label">{{ t('agents.fields.workspace') }}</label>
              <select
                v-model="form.workspaceId"
                class="form-input"
                @change="onWorkspaceFormChange"
              >
                <option v-for="ws in workspaceStore.workspaces" :key="ws.id" :value="String(ws.id)">
                  {{ ws.name }}
                </option>
              </select>
              <p class="form-hint">
                {{ editingAgent ? t('agents.fields.workspaceEditHint') : t('agents.fields.workspaceHint') }}
              </p>
            </div>
            <div class="form-group full-width">
              <label class="form-label">{{ t('agents.fields.workspaceBasePath') }}</label>
              <input v-model="form.workspaceBasePath" class="form-input" :placeholder="t('agents.placeholders.workspaceBasePath')" />
              <p class="form-hint">{{ t('agents.fields.workspaceBasePathHint') }}</p>
            </div>
            <!--
              Identity triad: role + goal + backstory map to H2 sections in
              the stored systemPrompt. The card tagline is derived from
              role + goal, so the Goal field shows a live preview to make
              the constraint visible while typing.
            -->
            <div class="form-group full-width">
              <label class="form-label">{{ t('agents.fields.role') }}</label>
              <input v-model="profileForm.role" class="form-input" :placeholder="t('agents.placeholders.role')" />
              <p class="form-hint">{{ t('agents.fields.roleHint') }}</p>
            </div>
            <div class="form-group full-width">
              <label class="form-label">{{ t('agents.fields.goal') }}</label>
              <input v-model="profileForm.goal" class="form-input" :placeholder="t('agents.placeholders.goal')" />
              <p class="form-hint" :class="{ 'form-hint--warn': taglinePreviewWidth > taglineSoftLimit }">
                <span class="form-hint__label">{{ t('agents.fields.taglinePreview') }}</span>
                <span class="form-hint__value">{{ taglinePreview || t('agents.messages.noTagline') }}</span>
                <span class="form-hint__counter">{{ taglinePreviewWidth }}/{{ taglineSoftLimit }}</span>
              </p>
            </div>
            <div class="form-group full-width">
              <label class="form-label">{{ t('agents.fields.backstory') }}</label>
              <textarea v-model="profileForm.backstory" class="form-textarea" rows="3" :placeholder="t('agents.placeholders.backstory')"></textarea>
              <p class="form-hint">{{ t('agents.fields.backstoryHint') }}</p>
            </div>
            <div class="form-group full-width">
              <label class="form-label">{{ t('agents.fields.description') }}</label>
              <input v-model="form.description" class="form-input" :placeholder="t('agents.placeholders.description')" />
            </div>
            <div class="form-group full-width">
              <details class="advanced-prompt">
                <summary class="advanced-prompt__summary">
                  {{ t('agents.fields.advanced') }}
                </summary>
                <label class="form-label">{{ t('agents.fields.extraInstructions') }}</label>
                <textarea v-model="profileForm.extra" class="form-textarea" rows="4" :placeholder="t('agents.placeholders.extraInstructions')"></textarea>
                <p class="form-hint">{{ t('agents.fields.extraInstructionsHint') }}</p>
                <div v-if="editingAgent" class="advanced-guide">
                  <div class="advanced-guide__info">
                    <span class="advanced-guide__title">{{ t('agents.guide.summary') }}</span>
                    <p class="advanced-guide__desc">{{ t('agents.guide.desc') }}</p>
                  </div>
                  <AgentGuideEditor :agent-id="editingAgent.id" />
                </div>
              </details>
            </div>
            <div class="form-group">
              <label class="form-label">{{ t('agents.fields.tags') }}</label>
              <div class="tags-editor" @click="($refs.tagInputEl as HTMLInputElement)?.focus()">
                <span v-for="tag in tagList" :key="tag" class="tag-chip tag-chip--editable">
                  {{ tag }}
                  <button type="button" class="tag-chip__remove" @click.stop="removeTag(tag)">×</button>
                </span>
                <input
                  ref="tagInputEl"
                  v-model="tagInput"
                  class="tags-editor__input"
                  :placeholder="tagList.length ? '' : t('agents.placeholders.tags')"
                  @keydown="onTagInputKeydown"
                  @compositionstart="tagComposing = true"
                  @compositionend="tagComposing = false; flushTagSeparators()"
                  @blur="commitTagInput"
                />
              </div>
              <p class="form-hint tags-hint">
                <template v-if="recentlyRemovedTag">
                  {{ t('agents.messages.tagRemoved', { tag: recentlyRemovedTag }) }}
                  <button type="button" class="tags-undo" @click="undoRemoveTag">{{ t('agents.fields.tagUndo') }}</button>
                </template>
                <template v-else>{{ t('agents.fields.tagsHint') }}</template>
              </p>
            </div>
            <div class="form-group">
              <label class="form-label">{{ t('agents.fields.enabled') }}</label>
              <label class="toggle-switch" style="margin-top: 6px;">
                <input type="checkbox" v-model="form.enabled" />
                <span class="toggle-slider"></span>
              </label>
            </div>
          </div>

          <!-- Skills Tab -->
          <div v-if="modalTab === 'skills'" class="binding-tab">
            <div class="binding-intro">
              <span class="binding-intro__kicker">{{ t('agents.binding.skillsKicker') }}</span>
              <p class="binding-intro__tagline">{{ t('agents.binding.skillsTagline') }}</p>
            </div>
            <!-- Issue #184: explicit "no skills" toggle. Empty selection
                 alone falls back to "inherit global default" (legacy
                 contract), so users who want zero skills in the context
                 need this dedicated bit. -->
            <div class="binding-disable-row">
              <label class="binding-disable-label">
                <input type="checkbox" v-model="form.skillsDisabled" class="binding-disable-checkbox" />
                <span class="binding-disable-text">
                  <strong>{{ t('agents.binding.disableAllSkills') }}</strong>
                  <span class="binding-disable-hint">{{ t('agents.binding.disableAllSkillsHint') }}</span>
                </span>
              </label>
            </div>
            <p class="binding-hint">{{ t('agents.binding.skillsHint') }}</p>
            <div v-if="availableSkills.length === 0" class="binding-empty">{{ t('agents.binding.noSkills') }}</div>
            <template v-else>
              <div class="binding-search" :class="{ 'binding-search--disabled': form.skillsDisabled }">
                <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                  <circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/>
                </svg>
                <input v-model="skillBindingSearch" :placeholder="t('agents.binding.searchSkills')" :disabled="form.skillsDisabled" />
              </div>
              <div v-if="filteredAvailableSkills.length === 0" class="binding-empty binding-empty--compact">{{ t('agents.binding.noMatchingSkills') }}</div>
              <div v-else class="binding-list" :class="{ 'binding-list--disabled': form.skillsDisabled }">
                <label
                  v-for="skill in filteredAvailableSkills"
                  :key="skill.id"
                  class="binding-item"
                  :class="{
                    selected: !form.skillsDisabled && selectedSkillIds.includes(skill.id),
                    'binding-item--inert': form.skillsDisabled,
                  }"
                >
                  <!-- Manual :checked instead of v-model: when skillsDisabled
                       is on, the stale picks still live in selectedSkillIds
                       (we keep them so flipping the toggle back off restores
                       the previous selection in one click). Driving the
                       checkbox from a derived expression lets us hide the
                       stale checked state from the user without mutating
                       the underlying array. The save path already clears
                       the array on send when the flag is on. -->
                  <input
                    type="checkbox"
                    :value="skill.id"
                    :checked="!form.skillsDisabled && selectedSkillIds.includes(skill.id)"
                    @change="onSkillToggle(skill.id, $event)"
                    class="binding-checkbox"
                    :disabled="form.skillsDisabled"
                  />
                  <span class="binding-icon"><SkillIcon :value="skill.icon" :size="20" :fallback="'🧩'" /></span>
                  <div class="binding-info">
                    <span class="binding-name">{{ resolveSkillName(skill) }}</span>
                    <span v-if="skill.description" class="binding-desc" :title="skill.description">{{ skill.description }}</span>
                  </div>
                  <span v-if="skill.version" class="binding-version">v{{ skill.version }}</span>
                </label>
              </div>
            </template>
          </div>

          <!-- Tools Tab — RFC-090 §9.2 调整 B: Advanced bypass for atomic
               tools not packaged as skills (e.g. datetime, delegate_agent).
               Skill bindings already auto-expand allowed-tools (§14.2), so
               the picker is collapsed by default to reduce noise. -->
          <div v-if="modalTab === 'tools'" class="binding-tab">
            <div class="binding-intro">
              <span class="binding-intro__kicker">{{ t('agents.binding.toolsKicker') }}</span>
              <p class="binding-intro__tagline">{{ t('agents.binding.toolsTagline') }}</p>
            </div>
            <!-- Issue #184 mirror of the skills tab: explicit opt-out so the
                 LLM advertises zero user-pickable tools (system-level
                 memory primitives still pass — see backend SYSTEM_LEVEL_TOOLS). -->
            <div class="binding-disable-row">
              <label class="binding-disable-label">
                <input type="checkbox" v-model="form.toolsDisabled" class="binding-disable-checkbox" />
                <span class="binding-disable-text">
                  <strong>{{ t('agents.binding.disableAllTools') }}</strong>
                  <span class="binding-disable-hint">{{ t('agents.binding.disableAllToolsHint') }}</span>
                </span>
              </label>
            </div>
            <!-- Issue #184: when the disable flag is on, treat the count as
                 zero for visual affordances — auto-open / count badge / chevron
                 should all behave as if there are no picks, matching the
                 "saving clears bindings" contract. The underlying array is
                 left intact so toggling the flag back off restores them. -->
            <details class="advanced-tools" :open="(!form.toolsDisabled && selectedToolNames.length > 0) || advancedToolsOpen">
              <summary class="advanced-tools-summary" @click.prevent="advancedToolsOpen = !advancedToolsOpen">
                <span class="advanced-tools-title">
                  {{ t('agents.binding.advancedToolsTitle') }}
                  <span v-if="!form.toolsDisabled && selectedToolNames.length > 0" class="advanced-tools-count">{{ selectedToolNames.length }}</span>
                </span>
                <span class="advanced-tools-chevron">{{ (advancedToolsOpen || (!form.toolsDisabled && selectedToolNames.length > 0)) ? '▾' : '▸' }}</span>
              </summary>
              <p class="binding-hint">{{ t('agents.binding.toolsHint') }}</p>
              <p class="binding-hint advanced-tools-note">{{ t('agents.binding.advancedToolsHint') }}</p>
              <p class="binding-hint advanced-tools-note">{{ t('agents.binding.toolUnionHint') }}</p>
              <div v-if="availableToolGroups.length > 0" class="binding-search">
                <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                  <circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/>
                </svg>
                <input v-model="toolBindingSearch" :placeholder="t('agents.binding.searchTools')" />
              </div>
              <!-- Render the empty state only when there is genuinely
                   nothing to show. availableTools can be empty while
                   availableToolGroups still contains a synthesized
                   orphan group (saved bindings whose tools dropped out
                   of the catalog) — that case must reach the list so
                   the user can clean those orphans up. -->
              <div v-if="availableToolGroups.length === 0" class="binding-empty">{{ t('agents.binding.noTools') }}</div>
              <div v-else-if="filteredAvailableToolGroups.length === 0" class="binding-empty binding-empty--compact">{{ t('agents.binding.noMatchingTools') }}</div>
              <div v-else class="binding-list">
                <template v-for="group in filteredAvailableToolGroups" :key="group.groupId">
                  <div class="binding-group-header">
                    <span>{{ group.label }}</span>
                  </div>
                  <label
                    v-for="tool in group.tools"
                    :key="tool.rowId || `${group.groupId}#${tool.rawName}#${tool.name}`"
                    class="binding-item"
                    :class="{
                      selected: !form.toolsDisabled && tool._isSelected,
                      'binding-item--stale': tool.stale,
                      'binding-item--unavailable': !tool.available,
                      'binding-item--inert': form.toolsDisabled,
                    }"
                    :title="[
                      tool.description,
                      !tool.available
                        ? t('agents.binding.toolUnavailableTooltip', { reason: tool.unavailableReason || '' })
                        : (tool.stale ? t('agents.binding.toolStaleTooltip') : '')
                    ].filter(Boolean).join('\n')"
                  >
                    <!-- Manual checkbox state. Two rows can share the
                         same tool.name (hash-collision twin or
                         duplicate-raw twin); v-model would auto-sync
                         both, so we drive each row's checked flag from
                         the pre-computed _isSelected derived in
                         availableToolGroups, which considers whether
                         this row's name is owned by a bindable twin.
                         Issue #184: gate visual checked-state on the
                         disable flag so stale picks don't show through
                         when "this agent uses no user-pickable tools"
                         is on. selectedToolNames is preserved so flipping
                         the toggle back off restores the prior selection. -->
                    <input
                      type="checkbox"
                      class="binding-checkbox"
                      :checked="!form.toolsDisabled && tool._isSelected"
                      :disabled="tool._isDisabled || form.toolsDisabled"
                      @change="onToolToggle(tool.name, $event)"
                    />
                    <span class="binding-icon">
                      <SkillIcon :value="tool.source === 'mcp' ? '🔌' : '🔧'" :size="20" :fallback="'🔧'" />
                    </span>
                    <div class="binding-info">
                      <span class="binding-name">{{ tool.rawName || tool.name }}</span>
                      <span v-if="tool.description" class="binding-desc">{{ tool.description }}</span>
                    </div>
                    <span v-if="tool.stale" class="binding-stale-badge">{{ t('agents.binding.toolStaleBadge') }}</span>
                    <span v-if="!tool.available" class="binding-unavailable-badge">{{ t('agents.binding.toolUnavailableBadge') }}</span>
                    <span v-else class="binding-type-badge">{{ tool.source }}</span>
                  </label>
                </template>
              </div>
            </details>
          </div>

          <!-- MCP Tab — server-level binding. Datasource MCP tools are
               exclusive: they only reach this agent through an explicit
               binding here. External MCP tools are auto-included when no
               MCP row is ticked, and ticking any server scopes the agent
               to the ticked servers. -->
          <div v-if="modalTab === 'mcp'" class="binding-tab">
            <div class="binding-intro">
              <span class="binding-intro__kicker">{{ t('agents.binding.mcpKicker') }}</span>
              <p class="binding-intro__tagline">{{ t('agents.binding.mcpTagline') }}</p>
            </div>
            <p class="binding-hint">{{ t('agents.binding.mcpHint') }}</p>
            <div v-if="mcpServerGroups.length > 0" class="binding-search">
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/>
              </svg>
              <input v-model="mcpBindingSearch" :placeholder="t('agents.binding.searchMcp')" />
            </div>
            <div v-if="mcpServerGroups.length === 0" class="binding-empty">{{ t('agents.binding.noMcpServers') }}</div>
            <div v-else-if="filteredMcpServerGroups.length === 0" class="binding-empty binding-empty--compact">{{ t('agents.binding.noMatchingMcp') }}</div>
            <div v-else class="binding-list">
              <label
                v-for="group in filteredMcpServerGroups"
                :key="group.providerId ?? group.label"
                class="binding-item"
                :class="{
                  selected: !form.toolsDisabled && group._isSelected,
                  'binding-item--stale': group.stale,
                  'binding-item--unavailable': group._isDisabled,
                  'binding-item--inert': form.toolsDisabled,
                }"
                :title="[group.description, group.stale ? t('agents.binding.toolStaleTooltip') : ''].filter(Boolean).join('\n')"
              >
                <input
                  type="checkbox"
                  class="binding-checkbox"
                  :checked="!form.toolsDisabled && group._isSelected"
                  :disabled="group._isDisabled || form.toolsDisabled"
                  @change="onMcpServerToggle(group, $event)"
                />
                <span class="binding-icon">
                  <SkillIcon value="🔌" :size="20" fallback="🔌" />
                </span>
                <div class="binding-info">
                  <span class="binding-name">{{ group.label }}</span>
                  <span v-if="group.rawNames.length" class="binding-desc">{{ group.rawNames.join(' · ') }}</span>
                </div>
                <span v-if="group.isDatasource" class="binding-group-note">{{ t('agents.binding.mcpDatasourceBadge') }}</span>
                <span v-else-if="!group._isSelected" class="binding-group-note">{{ t('agents.binding.mcpAutoIncludedBadge') }}</span>
                <span v-if="group.stale" class="binding-stale-badge">{{ t('agents.binding.toolStaleBadge') }}</span>
                <span v-if="group._isDisabled" class="binding-unavailable-badge">{{ t('agents.binding.toolUnavailableBadge') }}</span>
              </label>
            </div>
          </div>

          <!-- Providers Tab — preferred-model chain (provider + model). Admin-only:
               ordinary accounts must not see or change model configuration. -->
          <div v-if="modalTab === 'providers' && isAdminRole" class="binding-tab">
            <p class="binding-hint">{{ t('agents.binding.providersHint') }}</p>
            <!-- Picked: ordered (provider, model) entries with up/down/remove -->
            <div v-if="selectedProviderPrefs.length" class="provider-pref-list">
              <div
                v-for="(pref, idx) in selectedProviderPrefs"
                :key="idx"
                class="provider-pref-item"
              >
                <span class="provider-pref-rank">{{ idx + 1 }}</span>
                <span class="provider-pref-name">{{ providerNameById(pref.providerId) }}</span>
                <select class="provider-pref-model" v-model="pref.modelId">
                  <option :value="null" :disabled="isProviderChoiceTaken(pref.providerId, null, idx)">
                    {{ t('agents.binding.providerDefaultModel') }}
                  </option>
                  <option
                    v-for="m in modelsForProvider(pref.providerId)"
                    :key="m.id"
                    :value="m.id"
                    :disabled="isProviderChoiceTaken(pref.providerId, m.id, idx)"
                  >
                    {{ m.modelName }}
                  </option>
                </select>
                <button class="provider-pref-btn" :disabled="idx === 0" @click="moveProviderEntry(idx, -1)">↑</button>
                <button class="provider-pref-btn" :disabled="idx === selectedProviderPrefs.length - 1" @click="moveProviderEntry(idx, 1)">↓</button>
                <button class="provider-pref-btn danger" @click="removeProviderEntry(idx)">✕</button>
              </div>
            </div>
            <div v-else class="binding-empty">{{ t('agents.binding.noProviderPreferences') }}</div>

            <!-- Pool: click to append an entry (same provider may repeat) -->
            <div v-if="availableProviders.length" class="provider-pref-pool">
              <p class="binding-hint" style="margin-top: 14px">{{ t('agents.binding.providersAddHint') }}</p>
              <button
                v-for="p in availableProviders"
                :key="p.id"
                class="provider-pref-add-btn"
                :disabled="!hasFreeProviderChoice(p.id)"
                @click="addProviderEntry(p.id)"
              >+ {{ p.name }}</button>
            </div>
          </div>

          <!-- Wiki / Knowledge Base Tab -->
          <div v-if="modalTab === 'wiki'" class="binding-tab">
            <div class="binding-intro">
              <span class="binding-intro__kicker">{{ t('agents.binding.wikiKicker') }}</span>
              <p class="binding-intro__tagline">{{ t('agents.binding.wikiTagline') }}</p>
            </div>
            <!-- Issue #304: explicit "no KBs" toggle. Empty selection alone
                 falls through to "inherit workspace-wide" (every KB visible,
                 context bloat for agents that don't need a KB), so an operator
                 who wants zero KBs needs this dedicated bit — mirrors the
                 skills_disabled / tools_disabled pattern. -->
            <div class="binding-disable-row">
              <label class="binding-disable-label">
                <input type="checkbox" v-model="form.wikiDisabled" class="binding-disable-checkbox" />
                <span class="binding-disable-text">
                  <strong>{{ t('agents.binding.disableAllWiki') }}</strong>
                  <span class="binding-disable-hint">{{ t('agents.binding.disableAllWikiHint') }}</span>
                </span>
              </label>
            </div>
            <p class="binding-hint">{{ t('agents.binding.wikiHint') }}</p>
            <div v-if="availableKBs.length === 0" class="binding-empty">{{ t('agents.binding.noKBs') }}</div>
            <template v-else>
              <p class="binding-hint" :class="{ 'binding-hint--warn': !form.wikiDisabled && selectedKbIds.length > 0 }">
                <template v-if="form.wikiDisabled">{{ t('agents.binding.wikiScopeNone') }}</template>
                <template v-else>{{ selectedKbIds.length === 0 ? t('agents.binding.wikiScopeAll') : t('agents.binding.wikiScopeLimited', { count: selectedKbIds.length }) }}</template>
              </p>
              <div class="binding-list" :class="{ 'binding-list--disabled': form.wikiDisabled }">
                <label
                  v-for="kb in availableKBs"
                  :key="kb.id"
                  class="binding-item"
                  :class="{
                    selected: !form.wikiDisabled && isKbInScope(kb.id),
                    'binding-item--inert': form.wikiDisabled,
                  }"
                >
                  <!-- Manual :checked (not v-model) so flipping the toggle
                       back on restores the previous picks in one click. Same
                       inert-checkbox trick the skills picker uses (issue #184). -->
                  <input
                    type="checkbox"
                    class="binding-checkbox"
                    :checked="!form.wikiDisabled && isKbInScope(kb.id)"
                    @change="toggleKbScope(kb.id)"
                    :disabled="form.wikiDisabled"
                  />
                  <span class="binding-icon">📚</span>
                  <div class="binding-info">
                    <span class="binding-name">{{ kb.name }}</span>
                    <span v-if="kb.description" class="binding-desc" :title="kb.description">{{ kb.description }}</span>
                  </div>
                  <!-- Primary toggle: only meaningful for in-scope KBs. -->
                  <button
                    type="button"
                    class="kb-primary-toggle"
                    :class="{ 'kb-primary-toggle--active': !form.wikiDisabled && selectedKBId === String(kb.id) }"
                    :disabled="form.wikiDisabled"
                    :title="t('agents.binding.wikiSetPrimary')"
                    @click.prevent.stop="setPrimaryKb(kb.id)"
                  >{{ selectedKBId === String(kb.id) ? t('agents.binding.wikiPrimary') : t('agents.binding.wikiSetPrimary') }}</button>
                  <!-- binding-version class reused for pageCount badge (same positioning as skill version) -->
                  <span v-if="kb.pageCount != null" class="binding-version">{{ t('agents.binding.wikiPages', { count: kb.pageCount }, `${kb.pageCount} pages`) }}</span>
                </label>
              </div>
            </template>
          </div>
        </div>
        <div class="modal-footer">
          <button class="mc-btn mc-btn--secondary" @click="closeModal">{{ t('common.cancel') }}</button>
          <button class="mc-btn mc-btn--primary" @click="saveAgent" :disabled="!form.name">
            {{ editingAgent ? t('agents.actions.update') : t('agents.actions.create') }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { STORAGE_KEYS } from '@/utils/storageKeys'
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { mcToast } from '@/composables/useMcToast'
import { mcConfirm } from '@/components/common/useConfirm'
import { agentApi, agentBindingApi, modelApi, skillApi, toolApi, templateApi, liveApi, wikiApi } from '@/api/index'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import type { Agent } from '@/types/index'
import SkillIcon from '@/components/common/SkillIcon.vue'
import AgentAvatar from '@/components/agents/AgentAvatar.vue'
import McPageHeader from '@/components/common/McPageHeader.vue'
import { AGENT_AVATAR_PRESETS, agentAvatarRoleText, isAgentAvatarIcon } from '@/utils/agentAvatars'
import LivePanel from '@/components/live/LivePanel.vue'
import PlanBoard from '@/components/agents/PlanBoard.vue'
import AgentGuideEditor from './Agents/components/AgentGuideEditor.vue'
import {
  emptyProfile,
  parsePrompt,
  serializePrompt,
  deriveTagline,
  taglineVisualWidth,
  TAGLINE_CJK_BUDGET,
  type AgentPromptProfile,
} from '@/utils/agentPromptProfile'
import { filterAgentBindingItems, filterAgentToolGroups } from '@/utils/agentBindingSearch'
import { useSkillName } from '@/composables/useSkillName'

const router = useRouter()
const route = useRoute()
const { t, locale } = useI18n()

const builtinAvatarPresets = computed(() =>
  AGENT_AVATAR_PRESETS.filter(preset => preset.group === 'builtin'),
)
const openpeepsAvatarPresets = computed(() =>
  AGENT_AVATAR_PRESETS.filter(preset => preset.group === 'openpeeps'),
)
const { resolveSkillName } = useSkillName()
const workspaceStore = useWorkspaceStore()
const agents = ref<Agent[]>([])
const searchText = ref('')
// 工作区筛选：'all' = 全部工作区（默认）；具体 id = 仅看该工作区的员工。
// 选具体工作区时会同步切换全局上下文（后端员工接口以 X-Workspace-Id 判定归属），
// 而 MainLayout 的 router-view key 含 currentWorkspaceId，切换会重建本组件。
// 因此筛选值用 sessionStorage 做「一次性」传递：重建时读回并立即删除，
// 保证从这里离开再进入员工页时回到默认的「全部工作区」。
const WS_FILTER_KEY = 'mc-agent-ws-filter'
const restoredFilter = sessionStorage.getItem(WS_FILTER_KEY)
if (restoredFilter != null) sessionStorage.removeItem(WS_FILTER_KEY)
const workspaceFilter = ref<string>(restoredFilter || 'all')
const activeFilter = ref('all')
// Tag filter (#146) — orthogonal to activeFilter; multi-select with AND
// (intersection) semantics. Empty array = no tag constraint.
const activeTags = ref<string[]>([])
/** 卡片右上角「更多」菜单当前展开的员工 id；null 表示全部收起。 */
const menuOpenId = ref<string | number | null>(null)
const showModal = ref(false)
const editingAgent = ref<Agent | null>(null)
const modalTab = ref<'basic' | 'skills' | 'tools' | 'mcp' | 'providers' | 'wiki'>('basic')
/** RFC-090 §9.2 调整 B — Tool picker is an Advanced bypass; collapsed by
 *  default but stays open as soon as the agent has any direct tool
 *  bindings, so existing users don't lose visibility on their picks. */
const advancedToolsOpen = ref(false)

// Binding state
const availableSkills = ref<any[]>([])
const availableTools = ref<any[]>([])
const skillBindingSearch = ref('')
const toolBindingSearch = ref('')

const filteredAvailableSkills = computed(() => filterAgentBindingItems(availableSkills.value, skillBindingSearch.value))

/**
 * Group the flat /tools/available payload by source so the picker
 * renders one section per origin (built-in, MCP per server). Groups
 * are stable in insertion order — built-in first because the API
 * returns them first, then MCP groups in server discovery order.
 *
 * <p>For each row we also pre-compute {@code _isSelected} /
 * {@code _isDisabled} so the template doesn't have to derive them from
 * {@code tool.name} alone. With hash-collision and duplicate-raw rows
 * sharing the same {@code name} as the bindable twin, naively using
 * {@code selectedToolNames.includes(tool.name)} would mark both checked
 * and let the user uncheck the unavailable one — the unchecked twin
 * would silently mutate the bound name. The pre-computed flags decouple
 * each row's UI state from any sibling row that shares its prefixed
 * name.
 */
const availableToolGroups = computed(() => {
  const groups: Record<string, { groupId: string; label: string; tools: any[] }> = {}
  const order: string[] = []

  // Names that any available row claims. Unavailable rows whose name is
  // also held by an available row are "shadowed" — they must never look
  // selected and must never accept a click. Unavailable rows whose name
  // ISN'T in this set are orphans (e.g. a saved binding whose tool got
  // removed upstream); the user must still be able to uncheck them.
  const bindableNames = new Set<string>()
  // Names that appear anywhere in availableTools (with either flag). Any
  // entry in selectedToolNames whose name is not in this set is a
  // "catalog-orphan" — saved before the upstream catalog dropped it —
  // and needs a synthesized row so the user can uncheck it.
  const knownNames = new Set<string>()
  for (const t of availableTools.value) {
    knownNames.add(t.name)
    if (t.available) bindableNames.add(t.name)
  }

  for (const t of availableTools.value) {
    // MCP rows are rendered server-level in the dedicated MCP tab.
    if (t.source === 'mcp') continue
    const key = t.groupId || (t.source === 'mcp' ? `mcp:${t.providerId}` : 'builtin')
    if (!groups[key]) {
      const label = t.group || (t.source === 'mcp' ? `MCP · ${t.providerName ?? ''}` : t.source || 'tools')
      groups[key] = { groupId: key, label, tools: [] }
      order.push(key)
    }

    const inSelection = selectedToolNames.value.includes(t.name)
    const isOrphanUnavailable = !t.available && !bindableNames.has(t.name)
    // selected: only the bindable row owns the name; orphan unavailable
    // rows reflect their own selection state so the user can clean them up.
    const _isSelected = (t.available || isOrphanUnavailable) && inSelection
    // disabled: shadowed rows are hard-disabled (let the bindable twin
    // own the click); orphan unavailable rows allow only "uncheck"
    // (currently-selected → enabled; not selected → disabled).
    const _isDisabled = !t.available && !(isOrphanUnavailable && inSelection)
    groups[key].tools.push({ ...t, _isSelected, _isDisabled, _isOrphanUnavailable: isOrphanUnavailable })
  }

  // Catalog-orphan synthesis: any name in the existing binding that
  // /tools/available no longer returns at all. The backend save path
  // permits removing such names ("keeps" don't validate), but without a
  // visible row the user has no way to trigger the removal. Render them
  // in their own group; uncheck removes them from selectedToolNames and
  // the synthesized row vanishes on the next computed pass (the name is
  // no longer in selectedToolNames).
  const orphanNames = selectedToolNames.value.filter((n) => !knownNames.has(n))
  if (orphanNames.length > 0) {
    const orphanGroupId = 'orphan'
    groups[orphanGroupId] = {
      groupId: orphanGroupId,
      label: t('agents.binding.toolOrphanGroup'),
      tools: orphanNames.map((n) => ({
        rowId: `orphan#${n}`,
        source: 'orphan',
        providerId: null,
        providerName: null,
        name: n,
        rawName: n,
        description: t('agents.binding.toolOrphanDescription'),
        group: t('agents.binding.toolOrphanGroup'),
        groupId: orphanGroupId,
        stale: false,
        available: false,
        unavailableReason: 'NOT_IN_CATALOG',
        // Always selected (it is, by definition, in selectedToolNames)
        // and always uncheckable so the user can remove it.
        _isSelected: true,
        _isDisabled: false,
        _isOrphanUnavailable: true,
      })),
    }
    order.push(orphanGroupId)
  }
  return order.map((k) => groups[k])
})

const filteredAvailableToolGroups = computed(() => filterAgentToolGroups(availableToolGroups.value, toolBindingSearch.value))

const mcpBindingSearch = ref('')

interface McpServerGroup {
  providerId: number | string | null
  label: string
  isDatasource: boolean
  stale: boolean
  toolNames: string[]
  rawNames: string[]
  description: string
  _isSelected: boolean
  _isDisabled: boolean
}

/**
 * One row per MCP server. Datasource MCP rows are exclusive (must be
 * bound explicitly); external servers are auto-included while no MCP
 * tool is ticked. Ticking a server binds every bindable tool it exposes,
 * which matches the runtime's server-level scope semantics.
 */
const mcpServerGroups = computed<McpServerGroup[]>(() => {
  const map = new Map<string, McpServerGroup>()
  for (const tool of availableTools.value) {
    if (tool.source !== 'mcp') continue
    const key = String(tool.providerId ?? tool.providerName ?? 'mcp')
    if (!map.has(key)) {
      map.set(key, {
        providerId: tool.providerId ?? null,
        label: tool.providerName || 'MCP',
        isDatasource: tool.providerType === 'datasource' || tool.exclusive === true,
        stale: false,
        toolNames: [],
        rawNames: [],
        description: '',
        _isSelected: false,
        _isDisabled: true,
      })
    }
    const group = map.get(key)!
    if (tool.stale) group.stale = true
    if (!group.description && tool.description) group.description = tool.description
    if (tool.available) {
      group.toolNames.push(tool.name)
      group.rawNames.push(tool.rawName || tool.name)
      group._isDisabled = false
    }
  }
  for (const group of map.values()) {
    group._isSelected = group.toolNames.length > 0
      && group.toolNames.every((n) => selectedToolNames.value.includes(n))
  }
  return [...map.values()]
})

const filteredMcpServerGroups = computed(() => {
  const q = mcpBindingSearch.value.trim().toLowerCase()
  if (!q) return mcpServerGroups.value
  return mcpServerGroups.value.filter((g) =>
    g.label.toLowerCase().includes(q) || g.rawNames.some((n) => n.toLowerCase().includes(q)),
  )
})

const selectedMcpServerCount = computed(() => mcpServerGroups.value.filter((g) => g._isSelected).length)

function onMcpServerToggle(group: McpServerGroup, event: Event) {
  const target = event.target as HTMLInputElement
  if (target.checked) {
    const next = new Set(selectedToolNames.value)
    for (const n of group.toolNames) next.add(n)
    selectedToolNames.value = [...next]
  } else {
    const drop = new Set(group.toolNames)
    selectedToolNames.value = selectedToolNames.value.filter((n) => !drop.has(n))
  }
}

/**
 * Manual checkbox handler — replaces v-model on the picker row so that
 * two rows sharing a tool name (collision/duplicate twins) don't drag
 * each other's selection state via Vue's v-model auto-sync.
 */
function onToolToggle(toolName: string, event: Event) {
  const target = event.target as HTMLInputElement
  if (target.checked) {
    if (!selectedToolNames.value.includes(toolName)) {
      selectedToolNames.value.push(toolName)
    }
  } else {
    selectedToolNames.value = selectedToolNames.value.filter((n) => n !== toolName)
  }
}

/**
 * Skill checkbox handler. Issue #184 — the row is driven by an explicit
 * {@code :checked} expression instead of {@code v-model} so the visual
 * checked state can be suppressed when {@code skillsDisabled} is on
 * without dropping the picks from {@code selectedSkillIds}. Toggling
 * the disable flag back off restores the prior selection in one click.
 */
function onSkillToggle(skillId: number | string, event: Event) {
  const target = event.target as HTMLInputElement
  if (target.checked) {
    if (!selectedSkillIds.value.includes(skillId as number)) {
      selectedSkillIds.value.push(skillId as number)
    }
  } else {
    selectedSkillIds.value = selectedSkillIds.value.filter((id) => id !== skillId)
  }
}
const selectedSkillIds = ref<number[]>([])
const selectedToolNames = ref<string[]>([])
// Agent wiki KB binding. `selectedKbIds` is the access scope: when non-empty
// the agent can only reach those KBs; empty = unrestricted (every KB in the
// workspace). `selectedKBId` is the default/primary KB among the scope, used
// by wiki tools when no kbId/kbName is given. IDs are strings (Snowflake).
const availableKBs = ref<any[]>([])
const selectedKBId = ref<string | null>(null)
const selectedKbIds = ref<string[]>([])

function isKbInScope(id: string | number): boolean {
  return selectedKbIds.value.includes(String(id))
}

/** Toggle a KB in/out of the access scope, keeping the primary consistent. */
function toggleKbScope(id: string | number) {
  const sid = String(id)
  const idx = selectedKbIds.value.indexOf(sid)
  if (idx >= 0) {
    selectedKbIds.value.splice(idx, 1)
    // Dropping the primary out of scope: fall back to another scoped KB.
    if (selectedKBId.value === sid) {
      selectedKBId.value = selectedKbIds.value[0] ?? null
    }
  } else {
    selectedKbIds.value.push(sid)
    // First KB added becomes the default primary automatically.
    if (selectedKBId.value === null) {
      selectedKBId.value = sid
    }
  }
}

/** Mark a KB as the default/primary; auto-adds it to the scope if needed. */
function setPrimaryKb(id: string | number) {
  const sid = String(id)
  if (!selectedKbIds.value.includes(sid)) {
    selectedKbIds.value.push(sid)
  }
  selectedKBId.value = sid
}
// Per-agent preferred-model chain. Each entry is a provider plus an optional
// pinned model (modelId null = the provider's default model). The same provider
// may appear more than once with different models. modelId is a string to keep
// Snowflake precision (Long is serialised as a string by the backend).
const availableProviders = ref<{ id: string; name: string }[]>([])
const selectedProviderPrefs = ref<Array<{ providerId: string; modelId: string | null }>>([])
// RFC-03 Lane G1: per-Agent model override picker — populated from the
// global enabled-models list, blank value means "fall back to default".
// id is a string (Snowflake serialised as string).
const availableModels = ref<Array<{ id: string; name: string; provider: string; modelName: string }>>([])

// Template selector state
const showTemplateSelector = ref(false)
const templates = ref<any[]>([])
const applyingTemplate = ref(false)

const filterTabs = [
  { key: 'agents.tabs.all', value: 'all' },
  { key: 'agents.tabs.react', value: 'react' },
  { key: 'agents.tabs.planExecute', value: 'plan_execute' },
  { key: 'agents.tabs.enabled', value: 'enabled' },
  { key: 'agents.tabs.disabled', value: 'disabled' },
]

const defaultForm = (): Partial<Agent> & { name: string; defaultThinkingLevel: string | null } => ({
  name: '',
  description: '',
  agentType: 'react',
  systemPrompt: '',
  modelName: '', // RFC-03 G1 — empty means "use global default"
  maxIterations: 10,
  // Empty so no literal glyph is pinned into form.icon — otherwise the
  // picker thinks the user picked an emoji explicitly and reopens on the
  // Emoji tab.
  icon: '',
  tags: '',
  enabled: true,
  defaultThinkingLevel: null,
  // 所属工作区：创建时默认当前工作区；后端 create 以 X-Workspace-Id header 为准，
  // 前端选择时同步 switchWorkspace 让 header 跟随。编辑态保留原工作区，保存成功后
  // 才切换上下文，避免 update 请求的 header 与员工实际归属不一致。
  workspaceId: undefined,
  // Agent type declares this as `string | undefined`; using `undefined` keeps
  // the Partial<Agent> shape happy without widening the type to allow null.
  workspaceBasePath: undefined,
  primaryKbId: null,
  // Issue #184 — explicit opt-out flags. Default false matches the legacy
  // "zero rows = inherit global default" contract for newly-created agents.
  skillsDisabled: false,
  toolsDisabled: false,
  // Issue #304 — same contract for the wiki/knowledge-base picker. Empty
  // selection alone would fall through to "inherit workspace-wide", so an
  // operator who wants zero KBs in the context needs this dedicated bit.
  wikiDisabled: false,
})

const form = ref(defaultForm())

// 用户上传的自定义头像（站内 URL 或外链），与 avatar:N 预设不同。
const customAvatarSrc = computed(() => /^(https?:\/\/|\/)/.test(form.value.icon || '') ? form.value.icon : '')
const avatarFileInput = ref<HTMLInputElement | null>(null)
const avatarUploading = ref(false)

function pickAvatarFile() {
  if (!avatarUploading.value) avatarFileInput.value?.click()
}

async function onAvatarFilePicked(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (!file.type.startsWith('image/')) {
    mcToast.error(t('agents.avatar.uploadType'))
    return
  }
  if (file.size > 5 * 1024 * 1024) {
    mcToast.error(t('agents.avatar.uploadTooLarge'))
    return
  }
  avatarUploading.value = true
  try {
    const res: any = await agentApi.uploadAvatar(file)
    const url = res?.data?.url
    if (!url) throw new Error('missing avatar url')
    form.value.icon = url
    mcToast.success(t('agents.avatar.uploadSuccess'))
  } catch {
    mcToast.error(t('agents.avatar.uploadFailed'))
  } finally {
    avatarUploading.value = false
  }
}

// Chip-style tag editor (#145). `form.tags` stays the comma-separated string
// source of truth for the API; the chips render a derived array. The input
// supports Enter / space / ASCII or full-width comma as separators, is
// IME-safe (won't commit a half-composed Chinese token on the candidate-
// confirming Enter), and offers a transient inline undo after removal.
const tagInput = ref('')
const tagComposing = ref(false)
const recentlyRemovedTag = ref<string | null>(null)
let undoTimer: ReturnType<typeof setTimeout> | null = null

// Stored value is comma-joined, so split on comma only — a stored tag may
// legitimately contain spaces, which the input tokenizer (below) would split.
const tagList = computed(() => (form.value.tags || '').split(',').map(s => s.trim()).filter(Boolean))

function setTags(list: string[]) {
  form.value.tags = list.join(',')
}
function addTags(tokens: string[]) {
  const merged = [...tagList.value]
  for (const raw of tokens) {
    const tag = raw.trim()
    if (tag && !merged.includes(tag)) merged.push(tag)
  }
  setTags(merged)
}
// Enter / blur: commit everything left in the box.
function commitTagInput() {
  addTags(tagInput.value.split(/[,，\s]+/))
  tagInput.value = ''
}
// Live typing: once a separator (comma / full-width comma / whitespace) lands,
// flush the completed tokens and keep any trailing partial in the box. v-model
// already suppresses updates mid-IME-composition, so this only runs on settled
// text; the guard is belt-and-suspenders.
function flushTagSeparators() {
  if (tagComposing.value || !/[,，\s]/.test(tagInput.value)) return
  const tokens = tagInput.value.split(/[,，\s]+/)
  const partial = /[,，\s]$/.test(tagInput.value) ? '' : (tokens.pop() ?? '')
  addTags(tokens)
  tagInput.value = partial
}
watch(tagInput, flushTagSeparators)

function onTagInputKeydown(e: KeyboardEvent) {
  if (e.isComposing || e.keyCode === 229) return
  if (e.key === 'Enter') {
    e.preventDefault()
    commitTagInput()
  } else if (e.key === 'Backspace' && !tagInput.value && tagList.value.length) {
    e.preventDefault()
    removeTag(tagList.value[tagList.value.length - 1])
  }
}
function removeTag(tag: string) {
  setTags(tagList.value.filter(t => t !== tag))
  recentlyRemovedTag.value = tag
  if (undoTimer) clearTimeout(undoTimer)
  undoTimer = setTimeout(() => { recentlyRemovedTag.value = null }, 5000)
}
function undoRemoveTag() {
  if (!recentlyRemovedTag.value) return
  addTags([recentlyRemovedTag.value])
  recentlyRemovedTag.value = null
  if (undoTimer) clearTimeout(undoTimer)
}

// Identity-triad fields displayed in the basic tab. Kept separate from
// `form.systemPrompt` so the textarea state stays predictable while the
// user types — we only flatten back to a single prompt at save time.
const profileForm = ref<AgentPromptProfile>(emptyProfile())
const taglineSoftLimit = TAGLINE_CJK_BUDGET

const taglinePreview = computed(() => deriveTagline(profileForm.value, form.value.description))
const taglinePreviewWidth = computed(() => taglineVisualWidth(taglinePreview.value))

/** Tagline shown on each agent card — derived from the stored systemPrompt
 *  and (as a fallback) the agent's description. Pure function, safe to call
 *  in the template. */
function agentTagline(agent: Agent): string {
  const profile = parsePrompt(agent.systemPrompt)
  return deriveTagline(profile, agent.description)
}

/** Parse an agent's comma-separated tags into a trimmed, non-empty, de-duped array. */
function agentTags(agent: Agent): string[] {
  const parsed = (agent.tags || '').split(',').map(t => t.trim()).filter(Boolean)
  return [...new Set(parsed)]
}

/** 员工卡片的工作区徽标文案：聚合接口返回 workspaceName，列表页兜底为空。 */
function agentWorkspaceName(agent: Agent): string {
  return agent.workspaceName || ''
}

/** 卡通头像的角色匹配文本：名称 + 标签 + 岗位描述。 */
function agentCartoonRole(agent: Agent): string {
  return agentAvatarRoleText(agent)
}

/** 岗位模板的展示名（跟随当前语言）。 */
function templateDisplayName(tpl: any): string {
  return locale.value === 'zh-CN' && tpl.nameZh ? tpl.nameZh : tpl.name
}

/** 岗位模板的头像匹配文本：中英文名称、描述与标签。 */
function templateAvatarRole(tpl: any): string {
  return [
    tpl.name,
    tpl.nameZh,
    tpl.description,
    tpl.descriptionZh,
    tpl.tags,
  ].filter(Boolean).join(' ')
}

/** 内置岗位模板 → 预设头像。未命中的自定义模板走角色/散列匹配。 */
const TEMPLATE_AVATAR_ICONS: Record<string, string> = {
  'code-reviewer': 'avatar:5',
  'customer-support': 'avatar:4',
  'data-analyst': 'avatar:1',
  'general-assistant': 'avatar:3',
  'product-assistant': 'avatar:2',
  'research-analyst': 'avatar:5',
}

function templateAvatarIcon(tpl: any): string {
  return TEMPLATE_AVATAR_ICONS[String(tpl?.id)] || ''
}

// Distinct tags across all agents, ordered by frequency (most-used first) so
// the filter bar surfaces the common categories. Hidden entirely when empty.
const availableTags = computed(() => {
  const freq = new Map<string, number>()
  for (const a of agents.value) {
    for (const tag of agentTags(a)) freq.set(tag, (freq.get(tag) ?? 0) + 1)
  }
  return [...freq.entries()].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0])).map(e => e[0])
})

// Cap the inline chips so a workspace with dozens of tags doesn't bury the
// roster under a wall of chips. Beyond the cap, a search box appears.
const TAG_FILTER_LIMIT = 12
const tagSearch = ref('')
const hasMoreTags = computed(() => availableTags.value.length > TAG_FILTER_LIMIT)

// Chips actually rendered. When searching, show every name match (no cap).
// Otherwise show the top-N frequent tags, but always append any selected tags
// that fell outside the cap so they stay deselectable.
const visibleTags = computed(() => {
  const q = tagSearch.value.trim().toLowerCase()
  if (q) return availableTags.value.filter(t => t.toLowerCase().includes(q))
  const top = availableTags.value.slice(0, TAG_FILTER_LIMIT)
  // Always surface selected tags outside the top-N — including ones that no
  // longer exist on any agent (edited/deleted) — so they stay deselectable
  // instead of silently filtering the roster with no chip to clear them.
  const extraActive = activeTags.value.filter(t => !top.includes(t))
  return [...top, ...extraActive]
})

function toggleTag(tag: string) {
  const i = activeTags.value.indexOf(tag)
  if (i >= 0) activeTags.value.splice(i, 1)
  else activeTags.value.push(tag)
}
function clearTagFilter() {
  activeTags.value = []
}

// 工作区筛选项：全部 + 每个可见工作区名
const workspaceFilterOptions = computed(() => {
  const opts = [{ value: 'all', label: t('agents.tabs.all') }]
  for (const ws of workspaceStore.workspaces) {
    opts.push({ value: String(ws.id), label: ws.name })
  }
  return opts
})

/** 工作区筛选（兼管全局上下文切换）：选具体工作区时同步 switchWorkspace。 */
async function onWorkspaceFilterChange(value: string) {
  workspaceFilter.value = value
  // 与当前上下文一致时不会重建，也就不需要一次性标记。
  if (value !== 'all' && value !== String(workspaceStore.currentWorkspaceId ?? '')) {
    sessionStorage.setItem(WS_FILTER_KEY, value)
    await workspaceStore.switchWorkspace(value)
  }
}

/** 创建表单选择工作区：同步切换全局上下文，让请求 header 的 X-Workspace-Id 跟随。 */
async function onWorkspaceFormChange() {
  // 编辑态必须先以原工作区作为 header 完成鉴权/迁移，保存成功后由 saveAgent 切换。
  if (editingAgent.value) return
  const id = form.value.workspaceId
  if (id && String(id) !== String(workspaceStore.currentWorkspaceId)) {
    await workspaceStore.switchWorkspace(String(id))
  }
}

const filteredAgents = computed(() => {
  let list = agents.value
  if (workspaceFilter.value !== 'all') {
    list = list.filter(a => String(a.workspaceId) === workspaceFilter.value)
  }
  if (searchText.value) {
    const q = searchText.value.toLowerCase()
    list = list.filter(a =>
      a.name.toLowerCase().includes(q) ||
      a.description?.toLowerCase().includes(q) ||
      a.tags?.toLowerCase().includes(q)
    )
  }
  if (activeFilter.value === 'react') list = list.filter(a => a.agentType === 'react')
  else if (activeFilter.value === 'plan_execute') list = list.filter(a => a.agentType === 'plan_execute')
  else if (activeFilter.value === 'enabled') list = list.filter(a => a.enabled)
  else if (activeFilter.value === 'disabled') list = list.filter(a => !a.enabled)
  // Tag filter: intersection — an agent must carry every selected tag.
  if (activeTags.value.length) {
    list = list.filter(a => {
      const tags = agentTags(a)
      return activeTags.value.every(t => tags.includes(t))
    })
  }
  return list
})

// Roster ↔ Live view switch — admin only. The running/stuck counts feed the
// segmented control's pulse + badge so you know whether Live is worth a look.
const isAdminRole = computed(() => (localStorage.getItem(STORAGE_KEYS.role) || 'user') === 'admin')
type AgentView = 'roster' | 'live' | 'plans'
const view = ref<AgentView>(
  isAdminRole.value && (route.query.view === 'live' || route.query.view === 'plans')
    ? (route.query.view as AgentView)
    : 'roster',
)
const liveRunning = ref(0)
const liveStuck = ref(0)
let livePollTimer: ReturnType<typeof setInterval> | null = null

function setView(next: AgentView) {
  view.value = next
  router.replace({ query: next === 'roster' ? {} : { view: next } })
}

async function refreshLiveCounts() {
  if (!isAdminRole.value) return
  try {
    const res: any = await liveApi.snapshot()
    const data = res?.data ?? res
    liveRunning.value = data?.summary?.running ?? 0
    liveStuck.value = data?.summary?.stuck ?? 0
  } catch {
    // Silent — stale value is preferable to a flapping number.
  }
}

onMounted(() => {
  loadAgents()
  // RFC-03 G1: load models once for the per-Agent override dropdown.
  // Failure is non-fatal — the dropdown just shows only "global default".
  loadAvailableModels()
  if (isAdminRole.value) {
    refreshLiveCounts()
    livePollTimer = setInterval(refreshLiveCounts, 10_000)
  }
  // 点击卡片外部收起「更多」菜单；按钮与弹层自身用 @click.stop 阻止冒泡。
  document.addEventListener('click', closeCardMenu)
})

onBeforeUnmount(() => {
  if (livePollTimer) clearInterval(livePollTimer)
  document.removeEventListener('click', closeCardMenu)
})

async function loadAgents() {
  try {
    // 跨工作区聚合：一次取回所有可见工作区的员工（含 workspaceName）
    const res: any = await agentApi.allWorkspaces()
    agents.value = res.data || []
  } catch {
    mcToast.error(t('agents.messages.loadFailed'))
  }
}

async function loadAvailableModels() {
  try {
    const res: any = await modelApi.listEnabled()
    const rows = Array.isArray(res?.data) ? res.data : []
    availableModels.value = rows
      .filter((m: any) => m && m.id != null)
      .map((m: any) => ({
        id: String(m.id),
        name: m.name || m.modelName || String(m.id),
        provider: m.provider || '',
        modelName: m.modelName || '',
      }))
  } catch {
    // Silent — the picker still works (empty list = only "default" option).
  }
}

function openCreateModal() {
  if (!isAdminRole.value) {
    mcToast.warning(t('agents.messages.createAdminOnly'))
    return
  }
  // Show template selector first
  showTemplateSelector.value = true
  loadTemplates()
}

function goCreateWizard() {
  if (!isAdminRole.value) {
    mcToast.warning(t('agents.messages.createAdminOnly'))
    return
  }
  router.push('/agents/create')
}

function openBlankCreateModal() {
  showTemplateSelector.value = false
  editingAgent.value = null
  form.value = defaultForm()
  // 创建时默认落在当前工作区（与请求 header 一致）
  form.value.workspaceId = String(workspaceStore.currentWorkspaceId ?? '')
  tagInput.value = ''
  recentlyRemovedTag.value = null
  profileForm.value = emptyProfile()
  modalTab.value = 'basic'
  skillBindingSearch.value = ''
  toolBindingSearch.value = ''
  selectedSkillIds.value = []
  selectedToolNames.value = []
  selectedProviderPrefs.value = []
  availableKBs.value = []
  selectedKBId.value = null
  selectedKbIds.value = []
  showModal.value = true
}

// Preferred-model chain helpers
function providerNameById(id: string): string {
  return availableProviders.value.find(p => p && p.id === id)?.name || id
}

// Enabled models offered by a given provider, for that entry's model dropdown.
function modelsForProvider(providerId: string) {
  return availableModels.value.filter(m => m && m.provider === providerId)
}

// Whether a specific (provider, model) — or the provider's default slot when
// modelId === null — is already chosen in another row. Keeps each
// (provider, model) unique across the chain. `exceptIdx` excludes one row
// (pass the current row's index so its own value stays selectable); pass -1
// to check against every row (used when appending).
function isProviderChoiceTaken(providerId: string, modelId: string | null, exceptIdx: number): boolean {
  return selectedProviderPrefs.value.some(
    (pref, i) => i !== exceptIdx && pref && pref.providerId === providerId && pref.modelId === modelId,
  )
}

// Whether the provider still has any free (provider, model) slot to add.
function hasFreeProviderChoice(providerId: string): boolean {
  if (!providerId) return false
  if (!isProviderChoiceTaken(providerId, null, -1)) return true
  return modelsForProvider(providerId).some(m => m && !isProviderChoiceTaken(providerId, m.id, -1))
}

// Append a new chain entry. The same provider may repeat across the chain,
// but each (provider, model) must stay unique: take the default slot if it is
// still free, otherwise the first unused model. If every option is already
// picked there is nothing to add.
function addProviderEntry(providerId: string) {
  if (!providerId) return
  if (!isProviderChoiceTaken(providerId, null, -1)) {
    selectedProviderPrefs.value.push({ providerId, modelId: null })
    return
  }
  const firstFree = modelsForProvider(providerId).find(
    m => m && !isProviderChoiceTaken(providerId, m.id, -1),
  )
  if (firstFree) {
    selectedProviderPrefs.value.push({ providerId, modelId: firstFree.id })
  }
}

function removeProviderEntry(idx: number) {
  selectedProviderPrefs.value.splice(idx, 1)
}

function moveProviderEntry(idx: number, dir: -1 | 1) {
  const next = idx + dir
  if (next < 0 || next >= selectedProviderPrefs.value.length) return
  const arr = selectedProviderPrefs.value
  ;[arr[idx], arr[next]] = [arr[next], arr[idx]]
}

async function loadTemplates() {
  try {
    const res: any = await templateApi.list()
    templates.value = res.data || []
  } catch {
    // Fallback: skip templates, open blank form
    openBlankCreateModal()
  }
}

async function applyTemplate(id: string) {
  applyingTemplate.value = true
  try {
    const res: any = await templateApi.apply(id)
    // 让新员工的卡片头像与刚选中的岗位预览保持一致：把预设头像写回 icon。
    const created = res?.data
    const tpl = templates.value.find(item => String(item.id) === String(id))
    const avatarIcon = tpl ? templateAvatarIcon(tpl) : ''
    if (created?.id && avatarIcon) {
      try {
        await agentApi.update(created.id, { ...created, icon: avatarIcon })
      } catch {
        // 头像写回失败不影响招聘本身；卡片会按岗位自动匹配。
      }
    }
    mcToast.success(t('agents.templates.applied'))
    showTemplateSelector.value = false
    await loadAgents()
  } catch (e: any) {
    mcToast.error(e?.message || t('agents.messages.saveFailed'))
  } finally {
    applyingTemplate.value = false
  }
}

async function openEditModal(
  agent: Agent,
  initialTab: 'basic' | 'skills' | 'tools' | 'providers' | 'wiki' = 'basic',
) {
  // 全貌视图里可能点到其他工作区的员工；先切到其归属工作区，保证后续
  // update/绑定接口的 X-Workspace-Id 与员工实际归属一致。
  if (agent.workspaceId && String(agent.workspaceId) !== String(workspaceStore.currentWorkspaceId ?? '')) {
    await workspaceStore.switchWorkspace(String(agent.workspaceId))
  }
  editingAgent.value = agent
  form.value = {
    name: agent.name,
    description: agent.description || '',
    agentType: agent.agentType,
    systemPrompt: agent.systemPrompt || '',
    modelName: agent.modelName || '',
    maxIterations: agent.maxIterations,
    icon: agent.icon || '',
    tags: agent.tags || '',
    enabled: agent.enabled,
    defaultThinkingLevel: (agent as any).defaultThinkingLevel || null,
    workspaceId: agent.workspaceId != null ? String(agent.workspaceId) : String(workspaceStore.currentWorkspaceId ?? ''),
    workspaceBasePath: agent.workspaceBasePath || undefined,
    primaryKbId: agent.primaryKbId != null ? String(agent.primaryKbId) : null,
    skillsDisabled: agent.skillsDisabled === true,
    toolsDisabled: agent.toolsDisabled === true,
    wikiDisabled: (agent as any).wikiDisabled === true,
  }
  tagInput.value = ''
  recentlyRemovedTag.value = null
  profileForm.value = parsePrompt(agent.systemPrompt)
  modalTab.value = initialTab
  skillBindingSearch.value = ''
  toolBindingSearch.value = ''
  showModal.value = true

  // Load available skills/tools/providers and current bindings in parallel
  try {
    const [skillsRes, toolsRes, providersRes, boundSkillsRes, boundToolsRes, providerPrefsRes] = await Promise.all([
      // RFC-042: /skills is now paginated; binding dropdown only needs enabled skills,
      // so listEnabled() is both semantically correct and shape-stable (returns array).
      skillApi.listEnabled(),
      // /tools/available aggregates built-in tools + every MCP-discovered
      // tool grouped by server, with stale/available flags so the picker
      // matches the runtime callback set exactly.
      toolApi.listAvailable(),
      // Options, not the full provider list: /models is admin-only, and a
      // workspace member editing an agent would 403 and fail this whole batch.
      modelApi.listProviderOptions(),
      agentBindingApi.listSkills(agent.id),
      agentBindingApi.listTools(agent.id),
      agentBindingApi.listProviderPreferences(agent.id),
    ])
    availableSkills.value = (skillsRes as any).data || []
    availableTools.value = (toolsRes as any).data || []
    // Pool of providers the user has actually configured — no point letting an
    // agent prefer a provider that doesn't exist on this deployment. The
    // options endpoint already drops unconfigured rows.
    const providerRows = Array.isArray((providersRes as any)?.data) ? (providersRes as any).data : []
    availableProviders.value = providerRows
      .filter((p: any) => p && p.id != null)
      .map((p: any) => ({ id: String(p.id), name: p.name || String(p.id) }))
    selectedSkillIds.value = ((boundSkillsRes as any).data || [])
      .filter((b: any) => b.enabled)
      .map((b: any) => b.skillId)
    selectedToolNames.value = ((boundToolsRes as any).data || [])
      .filter((b: any) => b.enabled)
      .map((b: any) => b.toolName)
    const prefRows = Array.isArray((providerPrefsRes as any)?.data) ? (providerPrefsRes as any).data : []
    selectedProviderPrefs.value = prefRows
      .filter((b: any) => b && b.enabled && b.providerId)
      .map((b: any) => ({
        providerId: String(b.providerId),
        // modelId arrives as a string (Long→String) or null; normalise to keep
        // the dropdown's option values type-aligned.
        modelId: b.modelId != null ? String(b.modelId) : null,
      }))
  } catch {
    mcToast.error(t('agents.messages.loadFailed'))
  }

  // KB request is caught separately so its error message is accurate.
  try {
    const [kbsRes, kbBindRes]: any = await Promise.all([
      wikiApi.listBindableKBs(),
      agentBindingApi.listKbs(agent.id),
    ])
    const bindableKBs = (kbsRes.data || []) as any[]
    availableKBs.value = bindableKBs
    const bindableIds = new Set(bindableKBs.map((kb: any) => String(kb.id)))
    // Access scope: keep only enabled rows that still resolve to a visible KB.
    selectedKbIds.value = ((kbBindRes.data || []) as any[])
      .filter((b: any) => b.enabled)
      .map((b: any) => String(b.kbId))
      .filter((id: string) => bindableIds.has(id))
    const primaryKbId = agent.primaryKbId != null ? String(agent.primaryKbId) : null
    selectedKBId.value = primaryKbId && bindableIds.has(primaryKbId)
      ? primaryKbId
      : null
  } catch {
    mcToast.error(t('agents.binding.wikiLoadFailed'))
  }
}

function closeModal() {
  showModal.value = false
  editingAgent.value = null
  skillBindingSearch.value = ''
  toolBindingSearch.value = ''
  availableKBs.value = []
  selectedKBId.value = null
  selectedKbIds.value = []
}

async function saveAgent() {
  try {
    const originalWorkspaceId = editingAgent.value?.workspaceId != null
      ? String(editingAgent.value.workspaceId)
      : null
    const targetWorkspaceId = form.value.workspaceId ? String(form.value.workspaceId) : null
    const workspaceChanged = !!(
      editingAgent.value && originalWorkspaceId && targetWorkspaceId
      && originalWorkspaceId !== targetWorkspaceId
    )
    if (workspaceChanged) {
      const ok = await mcConfirm({
        title: t('agents.messages.rebindConfirmTitle'),
        message: t('agents.messages.rebindConfirm'),
      })
      if (!ok) return
      // 技能和知识库是按工作区隔离的：迁移后旧绑定全部失效，先清空选择并
      // 打开 opt-out 开关，避免后续绑定保存把旧工作区资源重新写进去。
      selectedSkillIds.value = []
      selectedKbIds.value = []
      selectedKBId.value = null
      form.value.primaryKbId = null
      form.value.skillsDisabled = true
      form.value.wikiDisabled = true
    }

    // Flatten the structured profile back to a single systemPrompt before
    // sending to the backend — the schema is unchanged, only the editor
    // exposes the H2 sections to the user.
    const serialized = serializePrompt(profileForm.value)
    const payload = { ...form.value, systemPrompt: serialized, primaryKbId: selectedKBId.value }

    let agentId: string | number
    if (editingAgent.value) {
      await agentApi.update(editingAgent.value.id, payload)
      agentId = editingAgent.value.id
      if (workspaceChanged && targetWorkspaceId) {
        // 迁移成功后全局上下文才跟随到目标工作区，后续绑定保存使用新 header。
        await workspaceStore.switchWorkspace(targetWorkspaceId)
        workspaceFilter.value = 'all'
      }
    } else {
      const res: any = await agentApi.create(payload)
      agentId = res.data?.id
    }

    // Sequential binding saves (issue #184). Two coupled concerns:
    //
    // 1. Disabled-flag intent must win over stale picks. The opt-out
    //    toggles only disable the picker visually — selectedSkillIds /
    //    selectedToolNames keep whatever was previously bound. If we sent
    //    those stale picks to setSkills/setTools while the flag is on, the
    //    backend's auto-clear self-heals the flag back to false (because
    //    "non-empty save = concrete commitment"), and the user's "disable
    //    everything" intent vanishes silently. So we clear the array here
    //    before sending — saving [] preserves the flag, and the runtime
    //    contract ("flag wins over rows") is honored.
    //
    // 2. Sequential order, not Promise.all. Parallel binding calls would
    //    leave half-applied state on a partial failure; serial means we
    //    know exactly which side persisted and can pull the authoritative
    //    server state back if anything throws.
    const skillIdsToSave = form.value.skillsDisabled ? [] : selectedSkillIds.value
    const toolNamesToSave = form.value.toolsDisabled ? [] : selectedToolNames.value

    if (agentId && editingAgent.value) {
      try {
        await agentBindingApi.setSkills(agentId, skillIdsToSave)
        await agentBindingApi.setTools(agentId, toolNamesToSave)
        // Provider/model preferences are admin-owned. Non-admins cannot see the
        // Providers tab, so skipping this call also prevents a failed/empty
        // load from wiping the admin's chain on save.
        if (isAdminRole.value) {
          await agentBindingApi.setProviderPreferences(agentId, selectedProviderPrefs.value)
        }
        // KB access scope. Issue #304: when wiki_disabled is on the agent
        // sees zero KBs regardless of the binding list, so clear the save
        // payload — same pattern as skills/tools above. Empty save leaves
        // the wiki_disabled flag untouched (the toggle owns the bit).
        const kbIdsToSave = form.value.wikiDisabled ? [] : selectedKbIds.value
        await agentBindingApi.setKbs(agentId, kbIdsToSave)
      } catch (bindingError: any) {
        mcToast.error(bindingError?.message || t('agents.messages.saveFailed'))
        // Pull the authoritative server state back into the editing form so
        // the user sees what actually persisted instead of stale picks.
        try {
          const fresh: any = await agentApi.get(agentId)
          if (fresh?.data) {
            await openEditModal(fresh.data)
          }
        } catch {
          // Reload failure on top of binding failure: best effort, stop here.
        }
        return
      }
    }

    mcToast.success(t('agents.messages.saveSuccess'))
    closeModal()
    await loadAgents()
  } catch (e: any) {
    mcToast.error(e?.message || t('agents.messages.saveFailed'))
  }
}

async function deleteAgent(agent: Agent) {
  const ok = await mcConfirm({
    title: t('agents.actions.delete'),
    message: t('agents.messages.deleteConfirm'),
    tone: 'danger',
  })
  if (!ok) return
  try {
    // 员工页是全工作区全貌，删除接口按 X-Workspace-Id 校验资源归属；
    // 先切到目标员工所属工作区，避免跨工作区删除被 403 拒绝。
    if (agent.workspaceId && String(agent.workspaceId) !== String(workspaceStore.currentWorkspaceId)) {
      await workspaceStore.switchWorkspace(String(agent.workspaceId))
    }
    await agentApi.delete(agent.id)
    mcToast.success(t('agents.messages.deleteSuccess'))
    await loadAgents()
  } catch (e: any) {
    mcToast.error(e?.message || t('agents.messages.deleteFailed'))
  }
}

async function goToAgentContextFor(agent: Agent) {
  // 员工页是全工作区全貌，目标员工可能不属于当前工作区。上下文文件接口
  // （listFiles/saveFile 等）按 X-Workspace-Id 请求头发送，且路由 /settings/agent-context
  // 需要当前工作区具备 manage:agents 能力；跳转前先切到目标员工所属工作区，
  // 保证请求 header 正确。
  if (agent.workspaceId && String(agent.workspaceId) !== String(workspaceStore.currentWorkspaceId)) {
    await workspaceStore.switchWorkspace(String(agent.workspaceId))
  }
  // 路由守卫在 requiredCapability 不满足时会把用户「静默」重定向到 /chat ——
  // 表现就是「点上下文却进了会话」。能力缺失往往只是上轮 /access 拉取失败或
  // 刚切工作区未就绪，所以这里强制重拉一次再判定；确实没有权限就明确告知，
  // 绝不让路由守卫悄悄改道到会话页。
  if (!workspaceStore.can('manage:agents')) {
    await workspaceStore.refreshAccess()
  }
  if (!workspaceStore.can('manage:agents')) {
    mcToast.error(t('agents.messages.contextNoPermission'))
    return
  }
  // 用命名路由跳转，避免路径匹配到别名/重定向时被改写到 /chat。
  await router.push({ name: 'SettingsAgentContext', query: { agentId: String(agent.id) } })
  // 兜底：能力恰好在导航期间变化时，守卫仍可能改写目标。别让用户莫名停在会话页。
  if (router.currentRoute.value.name !== 'SettingsAgentContext') {
    mcToast.error(t('agents.messages.contextNoPermission'))
  }
}

/** Card primary action: open a chat with this agent. */
async function goToChat(agent: Agent) {
  if (agent.enabled === false) {
    mcToast.warning(t('agents.messages.offlineCannotChat'))
    return
  }
  // 员工页是全工作区全貌，目标员工可能不属于当前工作区；而聊天页的员工
  // 列表按当前工作区加载，agentId 不在列表中会被丢弃并回退成"默认选第一个"。
  // 跳转前先切到目标员工所属工作区，保证聊天页能直接锁定该员工。
  // locked=1 通知聊天页：本次是从员工入口进入，左侧会话列表只显示该员工的
  // 对话并隐藏员工筛选下拉，避免看到其他员工的会话。
  if (agent.workspaceId && String(agent.workspaceId) !== String(workspaceStore.currentWorkspaceId)) {
    await workspaceStore.switchWorkspace(String(agent.workspaceId))
  }
  router.push({ path: '/chat', query: { agentId: String(agent.id), locked: '1' } })
}

async function toggleAgent(agent: Agent) {
  try {
    await agentApi.update(agent.id, { ...agent, enabled: !agent.enabled })
    mcToast.success(t('agents.messages.toggleSuccess'))
    await loadAgents()
  } catch {
    mcToast.error(t('agents.messages.toggleFailed'))
  }
}

// ==================== 卡片「更多」菜单 ====================

function toggleCardMenu(agent: Agent) {
  menuOpenId.value = menuOpenId.value === agent.id ? null : agent.id
}

function closeCardMenu() {
  menuOpenId.value = null
}

type CardMenuAction = 'context' | 'edit' | 'toggle' | 'delete'

async function runCardMenuAction(agent: Agent, action: CardMenuAction) {
  menuOpenId.value = null
  if (action === 'context') return goToAgentContextFor(agent)
  if (action === 'edit') return openEditModal(agent)
  if (action === 'toggle') return toggleAgent(agent)
  return deleteAgent(agent)
}
</script>

<style scoped>
.agents-page { gap: 18px; }

/* ===== Roster / Live segmented switch ===== */
/* Lives in the header row, level with the New Employee button. */
.view-switch {
  display: inline-flex;
  background: var(--mc-bg-sunken);
  border: 1px solid var(--mc-border-light);
  border-radius: 999px;
  padding: 4px;
  gap: 2px;
}

.view-seg {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 6px 18px;
  border-radius: 999px;
  border: none;
  background: transparent;
  color: var(--mc-text-secondary);
  font-size: 13.5px;
  font-weight: 500;
  font-family: inherit;
  cursor: pointer;
  transition: background 0.2s ease, color 0.2s ease, box-shadow 0.2s ease;
}

.view-seg:hover {
  color: var(--mc-text-primary);
}

.view-seg.is-active {
  background: var(--mc-bg-elevated);
  color: var(--mc-text-primary);
  font-weight: 600;
  box-shadow: 0 1px 3px var(--agents-view-seg-is-active-shadow);
}

/* Pulsing dot — the Live segment is alive when runs are in flight. */
.seg-pulse {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: hsl(140, 55%, 48%);
  animation: seg-pulse 2.4s ease-in-out infinite;
}

@keyframes seg-pulse {
  0%, 100% { box-shadow: 0 0 0 0 hsla(140, 55%, 50%, 0.5); }
  50%      { box-shadow: 0 0 0 5px hsla(140, 55%, 50%, 0); }
}

.seg-count {
  font-family: ui-monospace, SFMono-Regular, 'JetBrains Mono', Menlo, Consolas, monospace;
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--mc-bg-muted);
  color: var(--mc-text-tertiary);
}

.view-seg.is-active .seg-count {
  background: var(--mc-accent-soft);
  color: var(--mc-accent);
}

/* Stuck runs turn the badge warm — you should look without switching. */
.seg-count.warn {
  background: hsla(20, 90%, 55%, 0.18);
  color: hsl(20, 75%, 42%);
}

html.dark .seg-count.warn {
  color: hsl(28, 80%, 70%);
}


.agents-toolbar { padding: 18px; }
/* 工作区全貌筛选条：导航区的 WorkspaceSwitcher 迁到员工页后的替代控件 */
.ws-filter-bar { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 12px; }
.ws-filter-bar__label { display: inline-flex; align-items: center; gap: 6px; font-size: 13px; font-weight: 600; color: var(--mc-text-secondary); }
.ws-filter-bar__label svg { color: var(--mc-primary); }
.ws-filter-bar__select { position: relative; display: inline-flex; align-items: center; }
.ws-filter-bar__select select {
  appearance: none;
  -webkit-appearance: none;
  padding: 8px 32px 8px 12px;
  border: 1px solid var(--mc-border);
  background: var(--mc-bg-muted);
  border-radius: 10px;
  font-size: 13px;
  font-weight: 600;
  color: var(--mc-text-primary);
  cursor: pointer;
  outline: none;
  min-width: 160px;
  transition: border-color 0.15s, background 0.15s;
}
.ws-filter-bar__select select:hover { background: var(--mc-bg-sunken); }
.ws-filter-bar__select select:focus { border-color: var(--mc-primary); }
.ws-filter-bar__arrow { position: absolute; right: 10px; pointer-events: none; color: var(--mc-text-tertiary); }
.filter-bar { display: flex; align-items: center; gap: 16px; flex-wrap: wrap; }
.search-box { display: flex; align-items: center; gap: 8px; background: var(--mc-bg-muted); border: 1px solid var(--mc-border); border-radius: 14px; padding: 10px 12px; flex: 1; max-width: 360px; }
.search-box svg { color: var(--mc-text-tertiary); flex-shrink: 0; }
.search-input { border: none; outline: none; font-size: 14px; color: var(--mc-text-primary); flex: 1; background: transparent; }
.filter-tabs { display: flex; gap: 6px; flex-wrap: wrap; }
.filter-tab { padding: 8px 14px; border: 1px solid var(--mc-border); background: var(--mc-bg-muted); border-radius: 999px; font-size: 13px; color: var(--mc-text-secondary); cursor: pointer; transition: all 0.15s; font-weight: 600; }
.filter-tab:hover { background: var(--mc-bg-sunken); }
.filter-tab.active { background: var(--mc-primary-bg); border-color: var(--mc-primary); color: var(--mc-primary); font-weight: 500; }
.tag-filter-bar { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-top: 12px; padding-top: 12px; border-top: 1px solid var(--mc-border); }
.tag-filter-bar__label { font-size: 12px; color: var(--mc-text-tertiary); font-weight: 600; margin-right: 2px; }
.tag-filter-chip { padding: 4px 12px; border: 1px solid var(--mc-border); background: var(--mc-bg-muted); border-radius: 999px; font-size: 12px; color: var(--mc-text-secondary); cursor: pointer; transition: all 0.15s; }
.tag-filter-chip:hover { background: var(--mc-bg-sunken); }
.tag-filter-chip.active { background: var(--mc-primary-bg); border-color: var(--mc-primary); color: var(--mc-primary); font-weight: 600; }
.tag-filter-search { padding: 4px 10px; border: 1px solid var(--mc-border); background: var(--mc-bg-muted); border-radius: 999px; font-size: 12px; color: var(--mc-text-primary); width: 120px; outline: none; }
.tag-filter-search:focus { border-color: var(--mc-primary); }
.tag-filter-bar__empty { font-size: 12px; color: var(--mc-text-tertiary); }
.tag-filter-clear { padding: 4px 10px; border: none; background: transparent; font-size: 12px; color: var(--mc-text-tertiary); cursor: pointer; text-decoration: underline; }
.tag-filter-clear:hover { color: var(--mc-text-secondary); }

/* Agent Card Grid */
.agent-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(330px, 1fr));
  gap: 18px;
}

.agent-card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px 16px 16px;
  transition: transform 0.16s ease, box-shadow 0.16s ease;
  cursor: default;
}

.agent-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 12px 30px var(--agents-agent-card-hover-shadow);
}

.agent-card--disabled {
  opacity: 0.62;
}

.agent-card--disabled .agent-card__portrait {
  filter: grayscale(0.85);
}

/* 菜单展开时抬高卡片，避免被后续卡片盖住 */
.agent-card--menu-open {
  z-index: 12;
}

/* ===== Banner: cartoon portrait + identity + status ===== */
.agent-card__banner {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 124px;
  /* 右侧留出 44px 给悬浮对话按钮，避免压住身份文字 */
  padding: 4px 44px 4px 2px;
  background: linear-gradient(
    135deg,
    var(--mc-bg-sunken) 0%,
    var(--mc-bg-sunken) 68%,
    var(--mc-primary-bg) 100%
  );
  border-radius: 14px;
  overflow: hidden;
}

.agent-card__portrait {
  width: 112px;
  height: 112px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  align-self: center;
  margin: 6px 0 6px 6px;
  background: var(--agents-agent-card-portrait-bg);
  border-radius: 14px;
  overflow: hidden;
}

.agent-card__portrait :deep(.agent-avatar) {
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.agent-card__identity {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 10px 0;
}

.agent-card__name {
  font-size: 17px;
  font-weight: 700;
  color: var(--mc-text-primary);
  margin: 0;
  letter-spacing: -0.02em;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 岗位一句话：保持单行，让卡片读起来是「谁 + 干什么」 */
.agent-card__tagline {
  font-size: 12.5px;
  color: var(--mc-text-secondary);
  margin: 0;
  line-height: 1.45;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  letter-spacing: -0.005em;
}

.agent-card__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 4px;
}

.agent-card__status {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px 2px 6px;
  border-radius: 999px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-elevated);
  color: var(--mc-text-tertiary);
  font-size: 11px;
  font-weight: 600;
  line-height: 1.5;
  white-space: nowrap;
}

.agent-card__status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.agent-card__status.is-online {
  color: var(--mc-success);
  border-color: color-mix(in srgb, var(--mc-success) 24%, transparent);
  background: color-mix(in srgb, var(--mc-success) 10%, transparent);
}

.agent-card__status.is-online .agent-card__status-dot {
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--mc-success) 16%, transparent);
}

/* 工作区全貌徽标：仅「全部工作区」视图显示 */
.agent-card__workspace {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 7px;
  background: var(--mc-primary-bg);
  color: var(--mc-primary);
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 600;
  line-height: 1.5;
  white-space: nowrap;
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
}
.agent-card__workspace svg { flex-shrink: 0; }

/* 右上角悬浮对话按钮 */
.agent-card__chat {
  position: absolute;
  right: 10px;
  top: 50%;
  transform: translateY(-50%);
  width: 36px;
  height: 36px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  background: var(--mc-bg-elevated);
  color: var(--mc-text-secondary);
  cursor: pointer;
  box-shadow: 0 2px 8px var(--agents-agent-card-chat-shadow);
  transition: all 0.15s;
}
.agent-card__chat:hover {
  color: var(--mc-primary);
  border-color: var(--mc-primary);
  background: var(--mc-primary-bg);
  transform: translateY(-50%) scale(1.04);
}

/* 右上角「更多」菜单 */
.agent-card__menu {
  position: absolute;
  top: 18px;
  right: 18px;
  z-index: 5;
}

.agent-card__menu-btn {
  width: 26px;
  height: 26px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--mc-text-tertiary);
  cursor: pointer;
  transition: all 0.15s;
}
.agent-card__menu-btn:hover {
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
}

.agent-card__menu-pop {
  position: absolute;
  top: 30px;
  right: 0;
  min-width: 150px;
  padding: 5px;
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border-light);
  border-radius: 11px;
  box-shadow: 0 12px 32px var(--agents-agent-card-menu-pop-shadow);
  z-index: 20;
}

.agent-card__menu-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 9px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--mc-text-secondary);
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;
  transition: all 0.12s;
}
.agent-card__menu-item:hover {
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
}
.agent-card__menu-item.is-danger:hover {
  background: var(--mc-danger-bg);
  color: var(--mc-danger);
}

/* 底部一行：左侧「资料」入口，右侧一句简介 */
.agent-card__footer {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  margin-top: auto;
}

.agent-card__docs {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 8px 11px;
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  background: var(--mc-bg-sunken);
  color: var(--mc-text-tertiary);
  font-family: inherit;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s, color 0.15s;
}
.agent-card__docs-count {
  font-size: 19px;
  font-weight: 700;
  line-height: 1;
  letter-spacing: -0.02em;
  color: var(--mc-text-primary);
  transition: color 0.15s;
}
.agent-card__docs-label {
  font-size: 11px;
  line-height: 1;
  color: var(--mc-text-tertiary);
  transition: color 0.15s;
}
.agent-card__docs:hover {
  border-color: var(--mc-primary);
  background: var(--mc-primary-bg);
  color: var(--mc-primary);
}
.agent-card__docs:hover .agent-card__docs-count,
.agent-card__docs:hover .agent-card__docs-label {
  color: var(--mc-primary);
}

.agent-card__desc {
  flex: 1;
  min-width: 0;
  margin: 0;
  padding-top: 2px;
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--mc-text-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.agent-card__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}
.agent-card__tag {
  font-size: 11px;
  padding: 2px 8px;
  background: var(--mc-bg-sunken);
  color: var(--mc-text-tertiary);
  border-radius: 999px;
  white-space: nowrap;
  cursor: pointer;
  transition: all 0.15s;
}
.agent-card__tag:hover { color: var(--mc-text-secondary); }
.agent-card__tag.active { background: var(--mc-primary-bg); color: var(--mc-primary); font-weight: 600; }

.tag { padding: 2px 8px; border-radius: 10px; font-size: 11px; font-weight: 500; }
.tag-item { background: var(--mc-bg-sunken); color: var(--mc-text-secondary); }
.text-muted { color: var(--mc-text-tertiary); }

.toggle-switch { position: relative; display: inline-block; width: 36px; height: 20px; cursor: pointer; flex-shrink: 0; }
.toggle-switch input { opacity: 0; width: 0; height: 0; }
.toggle-slider { position: absolute; inset: 0; background: var(--mc-border); border-radius: 20px; transition: 0.2s; }
.toggle-slider::before { content: ''; position: absolute; width: 14px; height: 14px; left: 3px; top: 3px; background: var(--mc-bg-elevated); border-radius: 50%; transition: 0.2s; }
.toggle-switch input:checked + .toggle-slider { background: var(--mc-primary); }
.toggle-switch input:checked + .toggle-slider::before { transform: translateX(16px); }

/* Empty state */
.empty-state { display: flex; flex-direction: column; align-items: center; justify-content: center; padding: 80px 20px; text-align: center; }
.empty-state h3 { font-size: 18px; font-weight: 600; color: var(--mc-text-primary); margin: 0 0 8px; }
.empty-state p { font-size: 14px; color: var(--mc-text-tertiary); margin: 0 0 24px; }

/* Modal */
.modal-overlay { position: fixed; inset: 0; background: var(--agents-modal-overlay-bg); display: flex; align-items: center; justify-content: center; z-index: 1000; padding: 20px; }
.modal { background: var(--mc-bg-elevated); border: 1px solid var(--mc-border); border-radius: 16px; width: 100%; max-width: 600px; max-height: 90vh; display: flex; flex-direction: column; box-shadow: 0 20px 60px var(--agents-modal-shadow); }
.modal-header { display: flex; align-items: center; justify-content: space-between; padding: 20px 24px; border-bottom: 1px solid var(--mc-border-light); }
.modal-header h2 { font-size: 18px; font-weight: 600; color: var(--mc-text-primary); margin: 0; }
.modal-close { width: 32px; height: 32px; border: none; background: none; cursor: pointer; color: var(--mc-text-tertiary); display: flex; align-items: center; justify-content: center; border-radius: 6px; }
.modal-close:hover { background: var(--mc-bg-sunken); color: var(--mc-text-primary); }
.modal-body { flex: 1; overflow-y: auto; padding: 20px 24px; }

/* Modal Tabs */
.modal-tabs { display: flex; gap: 4px; margin-bottom: 20px; border-bottom: 1px solid var(--mc-border-light); padding-bottom: 0; }
.modal-tab {
  padding: 8px 16px; border: none; background: none; cursor: pointer;
  font-size: 13px; font-weight: 500; color: var(--mc-text-tertiary);
  border-bottom: 2px solid transparent; margin-bottom: -1px; transition: all 0.15s;
  display: inline-flex; align-items: center; gap: 6px;
}
.modal-tab:hover { color: var(--mc-text-primary); }
.modal-tab.active { color: var(--mc-primary); border-bottom-color: var(--mc-primary); }
.tab-badge {
  display: inline-flex; align-items: center; justify-content: center;
  min-width: 18px; height: 18px; padding: 0 5px;
  border-radius: 9px; background: var(--mc-primary); color: white;
  font-size: 11px; font-weight: 600;
}
/* Issue #184: "off" variant for the disable-all state. Neutral grey instead
   of brand orange because the badge represents a constraint, not a count. */
.tab-badge--off {
  min-width: auto; padding: 0 8px;
  background: var(--mc-bg-sunken);
  color: var(--mc-text-tertiary);
  border: 1px solid var(--mc-border-light);
}

/* Binding Tab */
.binding-tab { min-height: 200px; }
.binding-hint { font-size: 13px; color: var(--mc-text-tertiary); margin: 0 0 16px; }

/* Tools/Skills semantic intro — names what the user is about to bind so the
   distinction between "atomic tool" and "trained workflow" is unmissable. */
.binding-intro {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 14px;
  margin: 0 0 14px;
  background: var(--mc-bg-muted);
  border-left: 3px solid var(--mc-primary);
  border-radius: 8px;
}
.binding-intro__kicker {
  font-size: 11px;
  font-weight: 700;
  color: var(--mc-primary);
  text-transform: uppercase;
  letter-spacing: 0.06em;
}
.binding-intro__tagline {
  font-size: 13px;
  color: var(--mc-text-secondary);
  line-height: 1.5;
  margin: 0;
}
.binding-empty { padding: 40px; text-align: center; color: var(--mc-text-tertiary); font-size: 14px; }
.binding-empty--compact { padding: 24px 12px; }
/* Issue #184 — opt-out row that sits above the picker list. */
.binding-disable-row {
  margin: 0 0 12px;
  padding: 12px 14px;
  border: 1px dashed var(--mc-border);
  border-radius: 8px;
  background: var(--mc-bg-sunken);
}
.binding-disable-label {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  cursor: pointer;
}
.binding-disable-checkbox {
  flex-shrink: 0;
  accent-color: var(--mc-primary);
  width: 16px;
  height: 16px;
  margin-top: 2px;
}
.binding-disable-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 13px;
  color: var(--mc-text-primary);
  line-height: 1.4;
}
.binding-disable-text strong { font-weight: 600; }
.binding-disable-hint {
  font-size: 12px;
  color: var(--mc-text-tertiary);
  line-height: 1.5;
}
/* When the opt-out is on, the picker list is still visible (so the user
   can see what they're disabling) but rendered inert — no hover affordance,
   greyed-out interactions. */
.binding-search--disabled,
.binding-list--disabled { opacity: 0.45; pointer-events: none; }
.binding-item--inert { cursor: not-allowed; }
.binding-search {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 10px;
  padding: 8px 10px;
  border: 1px solid var(--mc-border);
  border-radius: 8px;
  background: var(--mc-bg-sunken);
  color: var(--mc-text-tertiary);
}
.binding-search svg { flex-shrink: 0; }
.binding-search input {
  width: 100%;
  min-width: 0;
  border: 0;
  outline: none;
  background: transparent;
  color: var(--mc-text-primary);
  font-size: 13px;
}
.binding-search input::placeholder { color: var(--mc-text-tertiary); }
.binding-list { display: flex; flex-direction: column; gap: 6px; }
.binding-item {
  display: flex; align-items: center; gap: 10px; padding: 10px 12px;
  border: 1px solid var(--mc-border-light); border-radius: 8px;
  cursor: pointer; transition: all 0.15s; background: var(--mc-bg);
}
.binding-item:hover { border-color: var(--mc-primary-light); background: var(--mc-bg-elevated); }
.binding-item.selected { border-color: var(--mc-primary); background: var(--agents-binding-item-selected-bg); }
.binding-checkbox { flex-shrink: 0; accent-color: var(--mc-primary); width: 16px; height: 16px; }
.binding-icon { font-size: 20px; flex-shrink: 0; }
.binding-info { flex: 1; display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.binding-name { font-size: 14px; font-weight: 500; color: var(--mc-text-primary); }
.binding-desc {
  font-size: 12px; color: var(--mc-text-tertiary); line-height: 1.4;
  display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical;
  overflow: hidden; white-space: normal;
}
/* reused for KB pageCount badge in wiki tab */
.binding-version { font-size: 11px; color: var(--mc-text-tertiary); flex-shrink: 0; }
/* Highlighted scope hint when the agent is restricted to a KB subset */
.binding-hint--warn { color: var(--mc-warning); }
/* "Set default" / "Default" toggle for the primary KB in the wiki tab */
.kb-primary-toggle {
  flex-shrink: 0;
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 6px;
  border: 1px solid var(--mc-border);
  background: transparent;
  color: var(--mc-text-tertiary);
  cursor: pointer;
  white-space: nowrap;
}
.kb-primary-toggle:hover { border-color: var(--mc-primary); color: var(--mc-primary); }
.kb-primary-toggle--active {
  background: var(--mc-primary);
  border-color: var(--mc-primary);
  color: var(--agents-kb-primary-toggle-active-text);
}
.binding-type-badge {
  font-size: 10px; padding: 2px 6px; border-radius: 4px; flex-shrink: 0;
  background: var(--mc-bg-sunken); color: var(--mc-text-tertiary); text-transform: uppercase;
}

/* Provider preference list (RFC-009 PR-3) */
.provider-pref-list { display: flex; flex-direction: column; gap: 6px; }
.provider-pref-item {
  display: flex; align-items: center; gap: 10px; padding: 8px 12px;
  border: 1px solid var(--mc-border-light); border-radius: 8px; background: var(--mc-bg-elevated);
}
.provider-pref-rank {
  width: 22px; height: 22px; border-radius: 50%;
  display: inline-flex; align-items: center; justify-content: center;
  background: var(--mc-primary); color: white; font-size: 11px; font-weight: 700; flex-shrink: 0;
}
.provider-pref-name { font-size: 14px; color: var(--mc-text-primary); flex: 0 0 auto; min-width: 96px; }
.provider-pref-model {
  flex: 1; min-width: 0; height: 28px; padding: 0 8px;
  border: 1px solid var(--mc-border-light); border-radius: 6px;
  background: var(--mc-bg); color: var(--mc-text-primary); font-size: 13px; cursor: pointer;
}
.provider-pref-btn {
  border: 1px solid var(--mc-border-light); background: var(--mc-bg);
  width: 26px; height: 26px; border-radius: 6px; cursor: pointer;
  font-size: 12px; color: var(--mc-text-secondary);
}
.provider-pref-btn:disabled { opacity: 0.35; cursor: not-allowed; }
.provider-pref-btn:not(:disabled):hover { border-color: var(--mc-primary); color: var(--mc-primary); }
.provider-pref-btn.danger:not(:disabled):hover { border-color: var(--mc-danger); color: var(--mc-danger); }
.provider-pref-pool { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 6px; }
.provider-pref-pool .binding-hint { width: 100%; }
.provider-pref-add-btn {
  border: 1px dashed var(--mc-border); background: transparent;
  padding: 4px 10px; border-radius: 6px; font-size: 12px; cursor: pointer;
  color: var(--mc-text-secondary);
}
.provider-pref-add-btn:hover { border-color: var(--mc-primary); color: var(--mc-primary); border-style: solid; }

/* minmax(0, 1fr) prevents nowrap children (e.g. the tagline preview)
   from forcing the grid track wider than the modal body. */
.form-grid { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 16px; }
.form-group { display: flex; flex-direction: column; gap: 6px; min-width: 0; }
.form-group.full-width { grid-column: 1 / -1; }
.form-label { font-size: 13px; font-weight: 500; color: var(--mc-text-secondary); }
.form-input, .form-textarea { padding: 8px 12px; border: 1px solid var(--mc-border); border-radius: 8px; font-size: 14px; color: var(--mc-text-primary); outline: none; transition: border-color 0.15s; background: var(--mc-bg-sunken); }
.form-input:focus, .form-textarea:focus { border-color: var(--mc-primary); box-shadow: 0 0 0 2px var(--agents-form-input-form-textarea-focus-focus-shadow); }
.form-textarea { resize: vertical; font-family: inherit; }

/* Inline guidance below an input. Used for the role/goal/backstory triad
   so the constraint (one short line, etc.) is visible while typing. */
.form-hint {
  font-size: 12px;
  color: var(--mc-text-tertiary);
  line-height: 1.5;
  margin: 2px 0 0;
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: baseline;
}
.form-hint__label {
  color: var(--mc-text-tertiary);
}
.form-hint__value {
  color: var(--mc-text-secondary);
  font-weight: 600;
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.form-hint__counter {
  font-variant-numeric: tabular-nums;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
  color: var(--mc-text-tertiary);
}
.form-hint--warn .form-hint__value,
.form-hint--warn .form-hint__counter {
  color: hsl(20, 78%, 48%);
}

/* Collapsible advanced-instructions block — the everyday user fills the
   triad and never opens this; power users can append free-form additions. */
.advanced-prompt { border: 1px dashed var(--mc-border); border-radius: 10px; padding: 0; }
.advanced-prompt[open] { padding: 12px 14px; }
.advanced-prompt__summary {
  list-style: none;
  cursor: pointer;
  padding: 10px 14px;
  font-size: 13px;
  font-weight: 600;
  color: var(--mc-text-secondary);
  user-select: none;
}
.advanced-prompt__summary::-webkit-details-marker { display: none; }
.advanced-prompt__summary::before {
  content: '▸';
  display: inline-block;
  margin-right: 6px;
  color: var(--mc-text-tertiary);
  font-size: 11px;
  transition: transform 0.15s;
}
.advanced-prompt[open] > .advanced-prompt__summary { padding: 0 0 8px; border-bottom: 1px solid var(--mc-border-light); margin-bottom: 8px; }
.advanced-prompt[open] > .advanced-prompt__summary::before { transform: rotate(90deg); }
.advanced-prompt .form-textarea { width: 100%; box-sizing: border-box; }
.advanced-guide {
  margin-top: 16px; display: flex; align-items: center; gap: 14px;
  padding: 12px 14px; border-radius: 10px; background: var(--mc-bg-sunken);
  border: 1px solid var(--mc-border-light);
}
.advanced-guide__info { flex: 1; min-width: 0; }
.advanced-guide__title { display: block; font-size: 13px; font-weight: 600; color: var(--mc-text-primary); }
.advanced-guide__desc { margin: 4px 0 0; font-size: 12px; line-height: 1.5; color: var(--mc-text-tertiary); }
.modal-footer { display: flex; justify-content: flex-end; gap: 10px; padding: 16px 24px; border-top: 1px solid var(--mc-border-light); }

@media (max-width: 900px) {
  .filter-bar {
    flex-direction: column;
    align-items: stretch;
  }

  .search-box {
    max-width: none;
  }
}

/* Template Selector */
.template-modal { max-width: 640px; }
.template-desc { font-size: 14px; color: var(--mc-text-secondary); margin: 0 0 18px; }

.template-grid { display: flex; flex-direction: column; gap: 10px; }

.template-card {
  display: flex; align-items: flex-start; gap: 14px; padding: 16px; cursor: pointer;
  border: 1px solid var(--mc-border); border-radius: 12px; transition: all 0.15s;
}
.template-card:hover { border-color: var(--mc-primary); background: var(--mc-primary-bg); }
.template-card.applying { opacity: 0.5; pointer-events: none; }

.template-icon {
  width: 56px;
  height: 56px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--agents-template-icon-bg);
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  overflow: hidden;
  flex-shrink: 0;
}
.template-icon :deep(.agent-avatar) {
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.template-info { flex: 1; min-width: 0; }
.template-name { font-size: 15px; font-weight: 600; color: var(--mc-text-primary); margin: 0 0 4px; }
.template-detail { font-size: 13px; color: var(--mc-text-secondary); margin: 0; line-height: 1.5; }

.template-tags { display: flex; flex-wrap: wrap; gap: 4px; align-self: flex-start; margin-top: 2px; }
.tag-chip { font-size: 11px; padding: 2px 8px; background: var(--mc-bg-sunken); color: var(--mc-text-tertiary); border-radius: 999px; white-space: nowrap; }

.tags-editor { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; min-height: 38px; padding: 6px 10px; border: 1px solid var(--mc-border); border-radius: 8px; background: var(--mc-bg-sunken); cursor: text; transition: border-color 0.15s; }
.tags-editor:focus-within { border-color: var(--mc-primary); box-shadow: 0 0 0 2px var(--agents-tags-editor-shadow); }
.tag-chip--editable { display: inline-flex; align-items: center; gap: 2px; font-size: 12px; padding: 3px 4px 3px 10px; background: var(--mc-bg); color: var(--mc-text-secondary); border: 1px solid var(--mc-border); }
.tag-chip__remove { display: inline-flex; align-items: center; justify-content: center; width: 18px; height: 18px; padding: 0; border: none; border-radius: 999px; background: var(--mc-bg-sunken); color: var(--mc-text-secondary); font-size: 15px; line-height: 1; cursor: pointer; transition: background 0.15s, color 0.15s; }
.tag-chip__remove:hover { background: var(--mc-danger); color: var(--agents-tag-chip-remove-hover-text); }
.tags-editor__input { flex: 1; min-width: 80px; border: none; outline: none; background: transparent; font-size: 14px; color: var(--mc-text-primary); padding: 2px 0; }
.tags-hint { margin-top: 6px; }
.tags-undo { border: none; background: transparent; padding: 0 2px; color: var(--mc-primary); font-size: inherit; cursor: pointer; text-decoration: underline; }

/* RFC-090 §9.2 调整 B — Advanced Tools picker (collapsed by default) */
.advanced-tools { border: 1px dashed var(--mc-border); border-radius: 12px; padding: 0; }
.advanced-tools[open] { padding: 12px 14px; }
.advanced-tools-summary { list-style: none; cursor: pointer; padding: 12px 14px; display: flex; align-items: center; justify-content: space-between; gap: 8px; user-select: none; color: var(--mc-text-secondary); font-size: 13px; font-weight: 600; }
.advanced-tools-summary::-webkit-details-marker { display: none; }
.advanced-tools[open] > .advanced-tools-summary { padding: 0 0 8px; border-bottom: 1px solid var(--mc-border-light); margin-bottom: 8px; }
.advanced-tools-title { display: inline-flex; align-items: center; gap: 8px; }
.advanced-tools-count { padding: 1px 8px; background: var(--mc-primary-bg); color: var(--mc-primary); border-radius: 999px; font-size: 11px; font-weight: 700; }
.advanced-tools-chevron { color: var(--mc-text-tertiary); font-size: 12px; }
.advanced-tools-note { font-style: italic; color: var(--mc-text-tertiary); margin-top: 4px; }

/* MCP group header: inline "auto-available" tag next to the label so users
   know enabled MCP tools work without being ticked. */
.binding-group-header { display: flex; align-items: center; gap: 8px; }
.binding-group-note {
  font-size: 11px;
  font-weight: 500;
  padding: 2px 8px;
  border-radius: 10px;
  background: color-mix(in srgb, var(--mc-primary) 12%, transparent);
  color: var(--mc-primary);
  cursor: help;
}

/* Employee avatar presets — built-in portraits + OpenPeeps busts. */
.avatar-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.avatar-group + .avatar-group {
  margin-top: 10px;
}
.avatar-group__label {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  text-transform: uppercase;
  color: var(--mc-text-tertiary);
}
.avatar-picker {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.avatar-option {
  width: 76px;
  padding: 6px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  background: var(--mc-bg-elevated);
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s, box-shadow 0.15s;
  font-family: inherit;
}
.avatar-option img {
  width: 46px;
  height: 46px;
  object-fit: cover;
  object-position: 50% 28%;
  border-radius: 6px;
  display: block;
}
.avatar-option span {
  font-size: 11px;
  color: var(--mc-text-tertiary);
  line-height: 1.2;
}
.avatar-option:hover {
  border-color: var(--mc-primary);
}
.avatar-option.active {
  border-color: var(--mc-primary);
  background: var(--mc-primary-bg);
  box-shadow: inset 0 0 0 1px var(--mc-primary);
}
.avatar-option.active span {
  color: var(--mc-primary);
  font-weight: 600;
}
.avatar-option__auto-icon {
  width: 46px;
  height: 46px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 8px;
  background: var(--mc-bg-sunken);
  color: var(--mc-text-tertiary);
  font-size: 18px;
  font-weight: 700;
}
.avatar-option--upload .avatar-option__auto-icon {
  background: var(--mc-primary-bg);
  color: var(--mc-primary);
  font-size: 22px;
}
.avatar-option--upload:disabled {
  opacity: 0.6;
  cursor: default;
}
.visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}
</style>
