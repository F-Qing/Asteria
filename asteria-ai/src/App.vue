<template>
  <router-view />
  <!-- 导入进度浮层：挂在路由之外，切页不销毁 -->
  <ImportProgressDock />
</template>

<script setup lang="ts">
import { onMounted } from 'vue'
import { useAppStore } from '@/stores/app'
import { useImportTaskStore } from '@/stores/importTask'
import ImportProgressDock from '@/components/business/ImportProgressDock.vue'

const appStore = useAppStore()
const importTaskStore = useImportTaskStore()

onMounted(() => {
  appStore.applyTheme()
  // 刷新页面后把没跑完的导入任务接回来（taskId 存在 localStorage 里）
  importTaskStore.resume()
})
</script>
