<template>
  <div class="mc-page-shell settings-shell">
    <div class="mc-page-frame settings-frame">
      <!-- Sidebar navigation is now rendered by the outer MainLayout.
           This component acts as a pure content shell. -->
      <div class="settings-content mc-surface-card">
        <div class="settings-content__inner">
          <router-view />
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { useRoute } from 'vue-router'
import { useI18n } from 'vue-i18n'

const route = useRoute()
const { t } = useI18n()
</script>

<style scoped>
.settings-shell {
  background: transparent;
  height: 100%;
  min-height: 0;
  overflow: hidden;
}

.settings-frame {
  height: min(calc(100vh - var(--mc-viewport-chrome)), 100%);
  min-height: 0;
  overflow: hidden;
}

.settings-content {
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  padding: 22px;
  height: 100%;
}

.settings-content__inner {
  height: 100%;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  padding-right: 4px;
}

@media (max-width: 900px) {
  .settings-frame {
    height: auto;
    min-height: calc(100vh - var(--mc-viewport-chrome));
    overflow: visible;
  }

  .settings-content {
    min-height: 0;
    overflow: visible;
  }

  .settings-content__inner {
    overflow: visible;
    padding-right: 0;
  }
}
</style>