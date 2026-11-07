<script setup lang="ts">
/**
 * 员工头像图片。优先使用编辑弹窗里选中的 `avatar:N` 预设，
 * 其次使用自定义图片 URL，最后按角色 / seed 自动匹配一张。
 * 员工卡片、选择器、计划看板统一走这里，保证同一员工各处显示同一张图。
 */
import { computed } from 'vue'
import { resolveAgentAvatarSrc } from '@/utils/agentAvatars'

const props = withDefaults(defineProps<{
  icon?: string | null
  seed?: string | number | null
  role?: string | null
  alt?: string
}>(), {
  icon: '',
  seed: '',
  role: '',
  alt: '',
})

const src = computed(() => resolveAgentAvatarSrc(props.icon, props.seed, props.role))
</script>

<template>
  <img class="agent-avatar" :src="src" :alt="alt" loading="lazy" draggable="false" />
</template>

<style scoped>
.agent-avatar {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
  user-select: none;
  -webkit-user-drag: none;
}
</style>