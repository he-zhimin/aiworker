<script setup lang="ts">
/**
 * 登录页品牌形象：程序化 Three.js 写实商务女性数字员工。
 * three 只在打开登录页时按需加载（异步 chunk），不进主包；
 * WebGL 不可用时回退为静态剪影，不阻塞页面。
 */
import { onBeforeUnmount, onMounted, ref } from 'vue'

const wrapRef = ref<HTMLDivElement | null>(null)
const failed = ref(false)

let disposeScene: (() => void) | null = null
let unmounted = false

onMounted(async () => {
  const el = wrapRef.value
  if (!el || unmounted) return
  try {
    const mod = await import('./digitalEmployeeScene')
    if (unmounted) {
      // 挂载后、加载完成前组件已卸载：不初始化，直接丢弃模块引用
      return
    }
    const handle = mod.createDigitalEmployeeScene(el, {
      reducedMotion: window.matchMedia('(prefers-reduced-motion: reduce)').matches,
    })
    disposeScene = handle.dispose
  } catch (err) {
    console.error('[DigitalEmployee3D] 3D 场景加载失败', err)
    failed.value = true
  }
})

onBeforeUnmount(() => {
  unmounted = true
  disposeScene?.()
  disposeScene = null
})
</script>

<template>
  <div class="de3d">
    <div v-show="!failed" ref="wrapRef" class="de3d__stage" aria-hidden="true"></div>
    <div v-if="failed" class="de3d__fallback" aria-hidden="true">
      <svg viewBox="0 0 200 260" fill="none" xmlns="http://www.w3.org/2000/svg">
        <circle cx="100" cy="62" r="30" fill="#c9d4e6" />
        <path d="M100 96c-30 0-46 18-50 44l-6 66h112l-6-66c-4-26-20-44-50-44z" fill="#1c2748" />
      </svg>
    </div>
  </div>
</template>

<style scoped>
.de3d {
  position: relative;
  width: 100%;
  aspect-ratio: 3 / 4;
  isolation: isolate;
}

.de3d__stage {
  position: absolute;
  inset: 0;
}

.de3d__stage canvas {
  display: block;
  width: 100% !important;
  height: 100% !important;
}

.de3d__fallback {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  opacity: 0.5;
}

.de3d__fallback svg {
  width: 60%;
  height: auto;
}
</style>
