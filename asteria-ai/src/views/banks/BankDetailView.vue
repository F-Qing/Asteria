<template>
  <div class="bank-detail-view">
    <template v-if="bank">
      <!-- 头部：题库名、题型统计、开始刷题（A6：与列表卡片共享元素配对） -->
      <GlassCard class="head-card" :style="`view-transition-name: bank-${bank.id}`">
        <div class="head-row">
          <div class="head-info">
            <div class="head-title">
              <h1>{{ bank.name }}</h1>
            </div>
            <div class="head-meta">
              <span>{{ bank.questionCount }} 题 · {{ bank.chapterCount }} 章</span>
              <span class="text-muted">{{ bank.fileName }} · {{ formatDate(bank.createdAt) }} 导入</span>
            </div>
            <div class="head-tags">
              <SoftTag v-if="bank.singleCount" variant="blue-gray">单选 {{ bank.singleCount }}</SoftTag>
              <SoftTag v-if="bank.multipleCount" variant="lavender">多选 {{ bank.multipleCount }}</SoftTag>
              <SoftTag v-if="bank.trueFalseCount" variant="mint">判断 {{ bank.trueFalseCount }}</SoftTag>
              <SoftTag v-if="bank.essayCount" variant="sakura">简答 {{ bank.essayCount }}</SoftTag>
              <SoftTag v-if="bank.fillBlankCount" variant="apricot">填空 {{ bank.fillBlankCount }}</SoftTag>
            </div>
          </div>
          <div class="head-actions">
            <SoftButton
              variant="outline"
              :icon="Sparkles"
              :loading="aiStarting"
              :disabled="aiRunning"
              @click="startAiParse"
            >
              {{ aiRunning ? 'AI 解析中…' : 'AI 解析' }}
            </SoftButton>
            <SoftButton :icon="Play" @click="configVisible = true">开始刷题</SoftButton>
          </div>
        </div>

        <!-- 题库内 AI 解析进度/结果（v1.0.7）：有任务、失败或仍有未解析题时出现 -->
        <div v-if="showAiPanel" class="ai-panel">
          <div class="ai-panel-head">
            <Sparkles :size="15" :stroke-width="1.8" />
            <span class="ai-panel-title">AI 解析</span>
            <SoftTag :variant="aiTagVariant">{{ aiTagText }}</SoftTag>
            <span class="ai-panel-meta text-muted">
              已解析 {{ aiStatus?.aiDoneCount ?? 0 }} 题 · 待解析 {{ aiStatus?.aiPendingCount ?? 0 }} 题
              <template v-if="(aiStatus?.aiFailedCount ?? 0) > 0">
                · 失败 {{ aiStatus?.aiFailedCount }} 题
              </template>
            </span>
          </div>
          <SoftProgress v-if="aiRunning" :value="aiPercent" show-text class="ai-progress" />
          <p v-if="aiStatus?.errorMessage" class="ai-error">{{ aiStatus.errorMessage }}</p>
        </div>
      </GlassCard>

      <div class="detail-grid">
        <GlassCard title="章节列表" class="chapters-card">
          <ChapterList
            :chapters="bank.chapters"
            selectable
            :selected-id="chapterId"
            @select="onChapterSelect"
          />
          <p v-if="bank.chapters.length" class="chapters-hint text-muted">
            点击章节可筛选下方题目，再点一次取消
          </p>
        </GlassCard>
        <WrongStatsPanel :bank-id="bank.id" :stats="wrongStats" />
      </div>

      <!-- 题目浏览：点章节 / 选题型 / 搜关键字 → 立刻刷新这一块（只读展示，含答案与解析） -->
      <div ref="questionsSectionRef">
        <GlassCard title="题目列表">
          <template #extra>
            <div class="questions-extra">
              <span v-if="selectedChapter" class="text-muted">已筛：{{ selectedChapter.name }}</span>
              <SoftButton v-if="chapterId != null" variant="ghost" :icon="X" @click="clearChapter">
                查看全部
              </SoftButton>
            </div>
          </template>
          <QuestionList :key="questionListKey" :bank-id="bank.id" :chapter-id="chapterId" />
        </GlassCard>
      </div>

      <PracticeConfigDialog v-model="configVisible" :bank-id="bank.id" :chapters="bank.chapters" />
    </template>

    <!-- API 失败 / 题库不存在 -->
    <GlassCard v-else>
      <EmptyState scene="compass" text="题库走丢了" hint="题库不存在，或后端服务尚未启动">
        <SoftButton variant="outline" :icon="ArrowLeft" @click="router.push('/banks')">返回题库列表</SoftButton>
      </EmptyState>
    </GlassCard>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import { Play, ArrowLeft, X, Sparkles } from 'lucide-vue-next'
import GlassCard from '@/components/base/GlassCard.vue'
import SoftButton from '@/components/base/SoftButton.vue'
import SoftTag from '@/components/base/SoftTag.vue'
import SoftProgress from '@/components/base/SoftProgress.vue'
import EmptyState from '@/components/base/EmptyState.vue'
import ChapterList from '@/components/business/ChapterList.vue'
import QuestionList from '@/components/business/QuestionList.vue'
import WrongStatsPanel from '@/components/business/WrongStatsPanel.vue'
import PracticeConfigDialog from '@/components/business/PracticeConfigDialog.vue'
import { getBank, getBankAiParseStatus, startBankAiParse } from '@/api/bank'
import { getWrongStats } from '@/api/practice'
import { useAiConfigStore } from '@/stores/aiConfig'
import { formatDate } from '@/utils/format'
import type { BankAiParseStatus, BankDetail, WrongStats } from '@/types'

const route = useRoute()
const router = useRouter()

const bank = ref<BankDetail | null>(null)
const wrongStats = ref<WrongStats | null>(null)
const configVisible = ref(false)

/* ── 题库内 AI 解析（v1.0.7） ── */
const aiConfig = useAiConfigStore()
const aiStatus = ref<BankAiParseStatus | null>(null)
const aiStarting = ref(false)
const questionListKey = ref(0)
let aiTimer: ReturnType<typeof setTimeout> | null = null

const aiRunning = computed(() => aiStatus.value?.status === 'RUNNING')
const aiPercent = computed(() => {
  const s = aiStatus.value
  if (!s || !s.totalCount) return 0
  return Math.min(100, Math.round((s.doneCount / s.totalCount) * 100))
})
/** 有任务进行中 / 失败 / 完成但仍有未解析题时，展示解析面板 */
const showAiPanel = computed(() => {
  const s = aiStatus.value
  if (!s) return false
  if (s.status === 'RUNNING' || s.status === 'FAILED') return true
  return s.aiPendingCount > 0 || s.aiFailedCount > 0
})
const aiTagText = computed(() => {
  switch (aiStatus.value?.status) {
    case 'RUNNING':
      return '进行中'
    case 'FAILED':
      return '中断'
    case 'SUCCESS':
      return '已完成'
    default:
      return '待解析'
  }
})
const aiTagVariant = computed<'sakura' | 'mint' | 'lavender' | 'blue-gray'>(() => {
  switch (aiStatus.value?.status) {
    case 'RUNNING':
      return 'lavender'
    case 'FAILED':
      return 'sakura'
    case 'SUCCESS':
      return 'mint'
    default:
      return 'blue-gray'
  }
})

/** 题目列表的章节筛选（undefined = 整库）；只存这一份状态，章节列表和题目列表都读它 */
const chapterId = ref<number | undefined>(undefined)
const questionsSectionRef = ref<HTMLElement | null>(null)

const selectedChapter = computed(
  () => bank.value?.chapters.find((c) => c.id === chapterId.value) ?? null
)

onMounted(async () => {
  const id = Number(route.params.id)
  if (!Number.isFinite(id)) return
  try {
    bank.value = await getBank(id)
  } catch {
    bank.value = null // 静默失败 → 空态
    return
  }
  try {
    wrongStats.value = await getWrongStats(id)
  } catch {
    wrongStats.value = null // 错题统计失败不影响主内容（面板显示空态）
  }
  // 进入页面就查一次解析状态：上次没跑完/中断的任务要能接着看到
  void loadAiStatus()
})

onBeforeUnmount(stopAiPolling)

/* ── 题库内 AI 解析（v1.0.7） ── */

async function loadAiStatus() {
  if (!bank.value) return
  try {
    aiStatus.value = await getBankAiParseStatus(bank.value.id)
    if (aiRunning.value) beginAiPolling()
  } catch {
    // 查询失败不打扰用户（可能是旧后端）；按钮点击时会再报错
  }
}

async function startAiParse() {
  if (!bank.value || aiRunning.value || aiStarting.value) return
  if (!aiConfig.isConfigured) {
    ElMessage.warning('请先在「设置」页配置 AI 服务（API Key / 模型 / Base URL）')
    router.push('/setting')
    return
  }
  aiStarting.value = true
  try {
    aiStatus.value = await startBankAiParse(bank.value.id)
    if (aiRunning.value) {
      beginAiPolling()
    } else {
      // 没有待解析的题：后端直接返回当前计数
      ElMessage.info(
        aiStatus.value?.aiPendingCount
          ? '已提交解析任务'
          : '这个题库的所有题目都已经有解析了'
      )
    }
  } catch {
    // 失败提示由 request 层统一给出
  } finally {
    aiStarting.value = false
  }
}

function beginAiPolling() {
  stopAiPolling()
  const tick = async () => {
    if (!bank.value) return
    try {
      const status = await getBankAiParseStatus(bank.value.id)
      aiStatus.value = status
      if (status.status === 'RUNNING') {
        aiTimer = setTimeout(tick, 2000)
        return
      }
      onAiFinished(status)
    } catch {
      // 轮询失败不终止：网络抖动后继续，直到拿到终态
      aiTimer = setTimeout(tick, 3000)
    }
  }
  aiTimer = setTimeout(tick, 1200)
}

function stopAiPolling() {
  if (aiTimer) {
    clearTimeout(aiTimer)
    aiTimer = null
  }
}

function onAiFinished(status: BankAiParseStatus) {
  // 解析结果体现在题目列表里 → 换 key 让列表重新拉一次
  questionListKey.value++
  if (status.status === 'SUCCESS') {
    ElNotification({
      title: 'AI 解析完成',
      message: `本次处理 ${status.doneCount} 题${status.failedCount ? `，失败 ${status.failedCount} 题（可再点一次重试）` : ''}`,
      type: status.failedCount ? 'warning' : 'success',
      duration: 5000
    })
  } else if (status.status === 'FAILED') {
    ElNotification({
      title: 'AI 解析未完成',
      message: status.errorMessage || '请检查 AI 配置后重试',
      type: 'error',
      duration: 8000
    })
  }
}

/** 点章节：没选中 → 选中并滚到题目列表；已选中 → 再点一次取消（同一个按钮开关） */
function onChapterSelect(id: number) {
  chapterId.value = chapterId.value === id ? undefined : id
  if (chapterId.value == null) return
  // 等 DOM 更新完再滚，否则题目列表还停在旧高度，滚动位置会偏
  void nextTick(() => {
    questionsSectionRef.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  })
}

function clearChapter() {
  chapterId.value = undefined
}
</script>

<style scoped>
.bank-detail-view {
  display: flex;
  flex-direction: column;
  gap: var(--space-5);
}
.head-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-5);
}
.head-title {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-bottom: var(--space-2);
}
.head-meta {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  font-size: 14px;
  color: var(--text-sub);
  margin-bottom: var(--space-3);
}
.head-tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.detail-grid {
  display: grid;
  grid-template-columns: 1fr 340px;
  gap: var(--space-5);
  align-items: start;
}
.chapters-hint {
  margin-top: var(--space-3);
  font-size: 13px;
}
.questions-extra {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  font-size: 13px;
}

/* ── 题库内 AI 解析（v1.0.7） ── */
.head-actions {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-shrink: 0;
}
.ai-panel {
  margin-top: var(--space-4);
  padding-top: var(--space-4);
  border-top: 1px solid var(--glass-line);
}
.ai-panel-head {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
  color: var(--primary-soft);
}
.ai-panel-title {
  font-weight: 600;
  color: var(--text-main);
  font-size: 14px;
}
.ai-panel-meta {
  font-size: 13px;
}
.ai-progress {
  margin-top: var(--space-3);
}
.ai-error {
  margin-top: var(--space-2);
  font-size: 13px;
  color: var(--error);
}
@media (max-width: 1024px) {
  .detail-grid {
    grid-template-columns: 1fr;
  }
}
</style>
