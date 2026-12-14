<template>
  <Transition name="dock">
    <div v-if="visible" class="dock glass" :class="{ collapsed }">
      <!-- 折叠态：只剩一枚小胶囊，长任务跑着不占地方 -->
      <button v-if="collapsed" type="button" class="dock-chip" @click="collapsed = false">
        <LoaderCircle v-if="busy" :size="15" :stroke-width="2" class="dock-spin" />
        <component v-else :is="stateIcon" :size="15" :stroke-width="2" class="dock-icon" :class="stateClass" />
        <span>{{ chipText }}</span>
        <span v-if="queuedCount" class="dock-badge">+{{ queuedCount }}</span>
      </button>

      <template v-else>
        <div class="dock-head">
          <LoaderCircle v-if="busy" :size="16" :stroke-width="2" class="dock-spin" />
          <component v-else :is="stateIcon" :size="16" :stroke-width="2" class="dock-icon" :class="stateClass" />
          <span class="dock-title">{{ title }}</span>
          <button
            type="button"
            class="dock-mini"
            :title="busy ? '收起（后台继续跑）' : '关闭'"
            @click="busy ? (collapsed = true) : close()"
          >
            <component :is="busy ? Minus : X" :size="14" :stroke-width="2" />
          </button>
        </div>

        <div class="dock-body">
          <SoftProgress v-if="busy" :value="percent" show-text class="dock-bar" />
          <p class="dock-sub">{{ subtitle }}</p>
          <p v-if="queuedCount" class="dock-queue">队列中还有 {{ queuedCount }} 个任务</p>
        </div>

        <div v-if="!busy" class="dock-foot">
          <SoftButton variant="ghost" @click="close">关闭</SoftButton>
          <SoftButton v-if="active?.bankId" variant="outline" :icon="ArrowRight" @click="goBank">
            查看题库
          </SoftButton>
        </div>
      </template>
    </div>
  </Transition>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { storeToRefs } from 'pinia'
import { ArrowRight, Check, FileText, LoaderCircle, Minus, TriangleAlert, X } from 'lucide-vue-next'
import SoftProgress from '@/components/base/SoftProgress.vue'
import SoftButton from '@/components/base/SoftButton.vue'
import { useImportTaskStore } from '@/stores/importTask'

/* 全站常驻的导入进度浮层：任务状态在 store 里，切页也能继续看。
   放在右下角，可折叠成小胶囊；导入页自己有大卡片，在那儿隐藏避免重复。 */

const route = useRoute()
const router = useRouter()
const imp = useImportTaskStore()
const { active, busy, percent, queuedCount } = storeToRefs(imp)

const collapsed = ref(false)

const visible = computed(() => !!active.value && route.path !== '/banks/import')

const stateIcon = computed(() => (active.value?.status === 'SUCCESS' ? Check : TriangleAlert))

const stateClass = computed(() => {
  if (active.value?.status === 'SUCCESS') return 'is-ok'
  if (active.value?.status === 'FAILED') return 'is-fail'
  return ''
})

const title = computed(() => {
  switch (active.value?.status) {
    case 'UPLOADING':
      return '正在上传文件'
    case 'QUEUED':
      return '排队等待中'
    case 'SUCCESS':
      return '导入完成'
    case 'FAILED':
      return '导入失败'
    default:
      return '正在导入题库'
  }
})

const subtitle = computed(() => {
  const a = active.value
  if (!a) return ''
  switch (a.status) {
    case 'UPLOADING':
      return `${a.fileName}　传输中 ${a.uploadPercent}%`
    case 'QUEUED':
      return a.fileName
    case 'PENDING':
      return `${a.fileName}　排队等待解析…`
    case 'PARSING':
      return `${a.fileName}　解析文档 → 识别题目…`
    case 'AI_FORMATTING':
      return `${a.fileName}　AI 整理格式中…`
    case 'AI_PROCESSING':
      return `${a.fileName}　AI 解析入库中…`
    case 'SUCCESS':
      return `《${a.bankName || a.fileName}》共识别 ${a.totalCount} 道题`
    default:
      return a.errorMessage || '文件解析失败，请检查文件内容'
  }
})

const chipText = computed(() => {
  const a = active.value
  if (!a) return ''
  if (a.status === 'SUCCESS') return '导入完成'
  if (a.status === 'FAILED') return '导入失败'
  return `导入中 ${percent.value}%`
})

function goBank() {
  const id = active.value?.bankId
  if (id) router.push(`/banks/${id}`)
}

function close() {
  collapsed.value = false
  imp.dismiss()
}
</script>

<style scoped>
.dock {
  position: fixed;
  right: var(--space-5);
  bottom: var(--space-5);
  z-index: 1500;
  width: 300px;
  padding: var(--space-4);
  border-radius: var(--radius-lg);
}
.dock.collapsed {
  width: auto;
  padding: 0;
  border-radius: var(--radius-pill);
}

.dock-chip {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  padding: 8px var(--space-4);
  border-radius: var(--radius-pill);
  font-size: 13px;
  font-weight: 500;
  color: var(--text-main);
  transition: var(--transition);
}
.dock-chip:hover {
  color: var(--primary);
}
.dock-badge {
  padding: 0 6px;
  border-radius: var(--radius-pill);
  background: var(--primary-bg);
  color: var(--primary);
  font-size: 11px;
}

.dock-head {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.dock-title {
  flex: 1;
  font-size: 14px;
  font-weight: 600;
  color: var(--text-main);
}
.dock-mini {
  width: 24px;
  height: 24px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  color: var(--text-muted);
  transition: var(--transition);
}
.dock-mini:hover {
  background: var(--blue-gray);
  color: var(--text-main);
}

.dock-body {
  margin-top: var(--space-3);
}
.dock-bar {
  margin-bottom: var(--space-2);
}
.dock-sub {
  font-size: 13px;
  line-height: 1.5;
  color: var(--text-sub);
  word-break: break-all;
}
.dock-queue {
  margin-top: var(--space-2);
  font-size: 12px;
  color: var(--text-muted);
}

.dock-foot {
  display: flex;
  justify-content: flex-end;
  gap: var(--space-2);
  margin-top: var(--space-3);
}
.dock-foot :deep(.soft-btn) {
  padding: 6px var(--space-4);
  font-size: 13px;
}

.dock-spin {
  flex-shrink: 0;
  color: var(--primary);
  animation: dock-rotate 0.9s linear infinite;
}
@keyframes dock-rotate {
  to {
    transform: rotate(360deg);
  }
}
.dock-icon {
  flex-shrink: 0;
}
.dock-icon.is-ok {
  color: var(--success);
}
.dock-icon.is-fail {
  color: var(--error);
}

.dock-enter-active,
.dock-leave-active {
  transition: opacity var(--duration-normal) var(--ease-standard),
    transform var(--duration-normal) var(--ease-out);
}
.dock-enter-from,
.dock-leave-to {
  opacity: 0;
  transform: translateY(12px) scale(0.98);
}

@media (max-width: 768px) {
  .dock {
    right: var(--space-4);
    bottom: var(--space-4);
    max-width: calc(100vw - 32px);
  }
  .dock:not(.collapsed) {
    width: calc(100vw - 32px);
  }
}
</style>
