<template>
  <div class="mc-page-shell">
    <div class="mc-page-frame">
      <div class="mc-page-inner">
        <div class="mc-page-header">
          <h1 class="mc-page-title">{{ t('nav.account') }}</h1>
        </div>

        <!-- 头像 -->
        <section class="mc-surface-card account-card">
          <h2 class="account-card__title">{{ t('account.avatar') }}</h2>
          <div class="account-avatar-row">
            <div class="account-avatar-preview">
              <img
                v-if="userProfile.avatar"
                :src="userProfile.avatar"
                :alt="userProfile.displayName"
              />
              <span v-else>{{ userProfile.initial }}</span>
            </div>
            <div class="account-avatar-actions">
              <div class="account-avatar-buttons">
                <button
                  type="button"
                  class="account-action"
                  :disabled="avatarUploading"
                  @click="pickAvatar"
                >
                  {{ avatarUploading ? t('account.avatarUploading') : t('account.avatarUpload') }}
                </button>
                <button
                  v-if="userProfile.avatar"
                  type="button"
                  class="account-action account-action--danger"
                  @click="removeAvatar"
                >
                  {{ t('account.avatarRemove') }}
                </button>
              </div>
              <p class="account-avatar-hint">{{ t('account.avatarHint') }}</p>
              <input
                ref="avatarInput"
                type="file"
                accept="image/png,image/jpeg,image/webp,image/gif"
                class="visually-hidden"
                @change="onAvatarPicked"
              />
            </div>
          </div>
        </section>

        <!-- 账号信息 -->
        <section class="mc-surface-card account-card">
          <h2 class="account-card__title">{{ t('account.profile') }}</h2>
          <dl class="account-fields">
            <div class="account-field">
              <dt>{{ t('account.username') }}</dt>
              <dd>{{ username }}</dd>
            </div>
            <div class="account-field">
              <dt>{{ t('account.role') }}</dt>
              <dd>{{ roleLabel }}</dd>
            </div>
          </dl>
        </section>

        <!-- 安全 -->
        <section class="mc-surface-card account-card">
          <h2 class="account-card__title">{{ t('account.security') }}</h2>
          <button type="button" class="account-action" @click="showChangePassword = true">
            <el-icon :size="16"><Lock /></el-icon>
            <span>{{ t('auth.changePassword') }}</span>
          </button>
        </section>

        <!-- 登录状态 -->
        <section class="mc-surface-card account-card">
          <h2 class="account-card__title">{{ t('account.session') }}</h2>
          <button type="button" class="account-action account-action--danger" @click="logout">
            <el-icon :size="16"><SwitchButton /></el-icon>
            <span>{{ t('nav.logout') }}</span>
          </button>
        </section>
      </div>
    </div>

    <ChangePasswordDialog v-model:visible="showChangePassword" />
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { Lock, SwitchButton } from '@element-plus/icons-vue'
import ChangePasswordDialog from '@/components/ChangePasswordDialog.vue'
import { useUserProfileStore } from '@/stores/useUserProfileStore'
import { authApi } from '@/api/index'
import { mcToast } from '@/composables/useMcToast'
import { logout } from '@/utils/auth'

const { t } = useI18n()
const userProfile = useUserProfileStore()

const showChangePassword = ref(false)
const avatarInput = ref<HTMLInputElement | null>(null)
const avatarUploading = ref(false)

const username = computed(() => userProfile.displayName)
const roleLabel = computed(() =>
  userProfile.role === 'admin' ? t('nav.roleAdmin') : t('nav.roleUser'),
)
onMounted(() => {
  void userProfile.load()
})

function pickAvatar() {
  if (!avatarUploading.value) avatarInput.value?.click()
}

async function onAvatarPicked(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (!file.type.startsWith('image/')) {
    mcToast.error(t('account.avatarType'))
    return
  }
  if (file.size > 5 * 1024 * 1024) {
    mcToast.error(t('account.avatarTooLarge'))
    return
  }
  avatarUploading.value = true
  try {
    const res: any = await authApi.uploadAvatar(file)
    const url = res?.data?.url
    if (!url) throw new Error('missing avatar url')
    userProfile.setAvatar(url)
    mcToast.success(t('account.avatarUploadSuccess'))
  } catch {
    mcToast.error(t('account.avatarUploadFailed'))
  } finally {
    avatarUploading.value = false
  }
}

async function removeAvatar() {
  try {
    await authApi.clearAvatar()
    userProfile.setAvatar('')
    mcToast.success(t('account.avatarRemoved'))
  } catch {
    mcToast.error(t('account.avatarRemoveFailed'))
  }
}
</script>

<style scoped>
.account-card {
  padding: 18px 20px;
  margin-bottom: 16px;
}

.account-card__title {
  margin: 0 0 14px;
  font-size: 15px;
  font-weight: 600;
  color: var(--mc-text-primary);
  letter-spacing: -0.01em;
}

.account-avatar-row {
  display: flex;
  align-items: center;
  gap: 18px;
  flex-wrap: wrap;
}

.account-avatar-preview {
  width: 72px;
  height: 72px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  overflow: hidden;
  background: linear-gradient(135deg, var(--mc-primary), var(--mc-primary-hover, #2563eb));
  color: #fff;
  font-size: 26px;
  font-weight: 600;
}

.account-avatar-preview img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.account-avatar-actions {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}

.account-avatar-buttons {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.account-avatar-hint {
  margin: 0;
  font-size: 12px;
  color: var(--mc-text-tertiary);
}

.account-action:disabled {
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

.account-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: 14px 24px;
  margin: 0;
}

.account-field dt {
  font-size: 12px;
  color: var(--mc-text-tertiary);
  margin-bottom: 4px;
}

.account-field dd {
  margin: 0;
  font-size: 14px;
  color: var(--mc-text-primary);
  word-break: break-all;
}

.account-action {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 9px 14px;
  border: 1px solid var(--mc-border);
  border-radius: 8px;
  background: var(--mc-bg-elevated);
  color: var(--mc-text-primary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease, background 0.15s ease;
}

.account-action:hover {
  border-color: var(--mc-primary);
  color: var(--mc-primary);
  background: var(--mc-primary-bg);
}

.account-action--danger:hover {
  border-color: var(--mc-danger);
  color: var(--mc-danger);
  background: var(--mc-danger-bg);
}
</style>