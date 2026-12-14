<template>
  <div class="bank-import-view">
    <!-- ── 当前任务：进度 / 结果（有任务时置顶；状态来自全局 store，切页不丢） ── -->
    <GlassCard v-if="active" class="progress-card">
      <div class="progress-head">
        <FileText :size="20" :stroke-width="1.6" />
        <div class="progress-file">
          <span class="file-name">{{ active.fileName }}</span>
          <span class="file-size">{{ formatFileSize(active.fileSize) }}</span>
        </div>
      </div>

      <template v-if="busy">
        <SoftProgress :value="percent" show-text class="progress-bar" />
        <div class="stage-line">
          <BreathingLoader small />
          <span>{{ stageText }}</span>
        </div>
      </template>

      <div v-else-if="active.status === 'SUCCESS'" class="result-block success">
        <div class="result-figure success"><Check :size="30" :stroke-width="2" /></div>
        <h3>导入完成</h3>
        <p class="text-muted">共识别 {{ active.totalCount }} 道题目，已整理入库</p>
        <div class="result-actions">
          <SoftButton variant="outline" @click="dismiss">继续导入</SoftButton>
          <SoftButton
            v-if="active.bankId"
            :icon="ArrowRight"
            @click="router.push(`/banks/${active.bankId}`)"
          >
            查看题库
          </SoftButton>
        </div>
      </div>

      <div v-else class="result-block failed">
        <div class="result-figure failed"><TriangleAlert :size="30" :stroke-width="1.6" /></div>
        <h3>导入失败</h3>
        <p class="error-msg">{{ active.errorMessage || '文件解析失败，请检查文件内容' }}</p>
        <p class="text-muted">数据已回滚，不会产生脏数据</p>
        <div class="result-actions">
          <SoftButton variant="outline" :icon="RotateCcw" @click="dismiss">重新上传</SoftButton>
          <SoftButton variant="ghost" @click="formatGuideVisible = true">查看格式要求</SoftButton>
        </div>
      </div>

      <!-- 队列：当前任务在跑时，后续提交的文件排在这里 -->
      <div v-if="queue.length" class="queue-list">
        <div class="queue-head">排队等待（{{ queue.length }}）</div>
        <div v-for="(job, i) in queue" :key="`${i}-${job.file.name}`" class="queue-item">
          <ListOrdered :size="14" :stroke-width="1.8" class="queue-icon" />
          <span class="queue-name">{{ job.file.name }}</span>
          <span class="queue-size">{{ formatFileSize(job.file.size) }}</span>
        </div>
      </div>
    </GlassCard>

    <!-- ── 上传表单：常驻；有任务在跑时按钮变成「加入队列」 ── -->
    <GlassCard title="导入题库" class="import-card">
      <el-upload
        ref="uploadRef"
        drag
        :auto-upload="false"
        :limit="1"
        accept=".docx,.pdf,.txt"
        :on-change="onFileChange"
        :on-exceed="onFileExceed"
        class="upload-area"
      >
        <CloudUpload :size="42" :stroke-width="1.4" class="upload-icon" />
        <div class="el-upload__text">拖拽文件到此处，或 <em>点击选择</em></div>
        <div class="upload-hint">支持 DOCX / PDF / TXT，单个文件 ≤ 20MB</div>
      </el-upload>

      <!-- 格式入口：解析不出题时用户能自助解决，不用猜 -->
      <div class="format-tip">
        <Info :size="14" :stroke-width="1.8" />
        <span>格式比较乱、怕识别不出来？</span>
        <button type="button" class="link-btn" @click="formatGuideVisible = true">
          查看格式要求 / 复制 AI 整理提示词
        </button>
      </div>

      <div class="form-rows">
        <!-- 导入方式：新建题库 / 追加到已有题库 -->
        <div class="form-row">
          <label class="form-label">导入方式</label>
          <el-radio-group v-model="importMode">
            <el-radio-button value="NEW">新建题库</el-radio-button>
            <el-radio-button value="APPEND">追加到已有题库</el-radio-button>
          </el-radio-group>
        </div>

        <div v-if="importMode === 'NEW'" class="form-row">
          <label class="form-label">题库名称（可选，默认取文件名）</label>
          <el-input v-model="bankName" placeholder="例如：数据库期末复习题库" />
        </div>

        <!-- 追加导入：目标题库 + 章节（选择已有章节 / 新建章节） -->
        <template v-else>
          <div class="form-row">
            <label class="form-label">目标题库</label>
            <el-select
              v-model="targetBankId"
              placeholder="选择题库"
              filterable
              class="w-full"
              @change="onTargetBankChange"
            >
              <el-option v-for="b in bankStore.banks" :key="b.id" :value="b.id" :label="b.name" />
            </el-select>
          </div>

          <div class="form-row">
            <label class="form-label">导入到哪个章节</label>
            <el-radio-group v-model="chapterMode">
              <el-radio-button value="EXISTING">选择已有章节</el-radio-button>
              <el-radio-button value="CUSTOM">新建章节</el-radio-button>
            </el-radio-group>
          </div>

          <div v-if="chapterMode === 'EXISTING'" class="form-row">
            <el-select
              v-model="chapterId"
              :loading="chaptersLoading"
              placeholder="选择章节（空章节会标出来）"
              filterable
              class="w-full"
            >
              <el-option
                v-for="c in chapters"
                :key="c.id"
                :value="c.id"
                :label="`${c.name}（${c.questionCount} 题）`"
              >
                <span>{{ c.name }}</span>
                <span class="opt-meta">
                  {{ c.questionCount === 0 ? '空章节' : `${c.questionCount} 题` }}
                </span>
              </el-option>
            </el-select>
            <p v-if="targetBankId && !chaptersLoading && !chapters.length" class="field-hint text-muted">
              该题库还没有章节，请切到「新建章节」输入一个名称。
            </p>
          </div>

          <div v-else class="form-row">
            <el-input
              v-model="chapterName"
              placeholder="章节名称，例如：第三章 数据库设计（同名章节会复用）"
            />
          </div>
        </template>

        <div class="form-row">
          <label class="form-label">AI 解析</label>
          <div style="display: flex; align-items: center; gap: 10px">
            <el-switch v-model="aiParse" />
            <span class="text-muted" style="font-size: 13px">
              导入后用 AI 逐题生成解析；没有答案的题会自动补答案（较慢，100 题约 3~8 分钟）。
              忘了勾也没关系，导入后可在题库详情页补解析。
            </span>
          </div>
        </div>
      </div>

      <div class="form-actions">
        <SoftButton variant="ghost" @click="router.push('/banks')">返回</SoftButton>
        <SoftButton :icon="CloudUpload" :disabled="!file" @click="startImport">
          {{ busy ? '加入队列' : '开始导入' }}
        </SoftButton>
      </div>
    </GlassCard>

    <!-- 标准格式说明 + AI 整理提示词（导入失败时也能直接打开） -->
    <FormatGuideDialog v-model="formatGuideVisible" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { storeToRefs } from 'pinia'
import { ElMessage } from 'element-plus'
import type { UploadFile, UploadFiles, UploadInstance, UploadRawFile } from 'element-plus'
import {
  CloudUpload,
  FileText,
  Check,
  TriangleAlert,
  ArrowRight,
  RotateCcw,
  Info,
  ListOrdered
} from 'lucide-vue-next'
import GlassCard from '@/components/base/GlassCard.vue'
import SoftButton from '@/components/base/SoftButton.vue'
import SoftProgress from '@/components/base/SoftProgress.vue'
import BreathingLoader from '@/components/base/BreathingLoader.vue'
import FormatGuideDialog from '@/components/business/FormatGuideDialog.vue'
import { useImportTaskStore } from '@/stores/importTask'
import { useBankStore } from '@/stores/bank'
import { getBank } from '@/api/bank'
import { formatFileSize } from '@/utils/format'
import type { Chapter, ImportChapterMode } from '@/types'

/* 任务状态与轮询都在 importTask store 里：
   页面卸载不再中断进度，刷新页面也能恢复（见 store 的 resume()）。 */

const router = useRouter()
const imp = useImportTaskStore()
const { active, busy, percent, queue } = storeToRefs(imp)

const MAX_SIZE = 20 * 1024 * 1024
const ALLOWED = ['docx', 'pdf', 'txt']

const uploadRef = ref<UploadInstance>()
const file = ref<File | null>(null)
const bankName = ref('')

/* ── 导入方式：新建题库 / 追加到已有题库（v1.0.7） ── */
const bankStore = useBankStore()
const importMode = ref<'NEW' | 'APPEND'>('NEW')
const targetBankId = ref<number | null>(null)
const chapterMode = ref<ImportChapterMode>('EXISTING')
const chapterId = ref<number | null>(null)
const chapterName = ref('')
const chapters = ref<Chapter[]>([])
const chaptersLoading = ref(false)

onMounted(() => {
  void bankStore.fetchBanks()
})

/** 切目标题库：拉它的章节列表，并默认选中第一个「空章节」（没有被题目占用，导入后好区分） */
async function onTargetBankChange() {
  chapterId.value = null
  chapterName.value = ''
  chapters.value = []
  if (targetBankId.value == null) return
  chaptersLoading.value = true
  try {
    const detail = await getBank(targetBankId.value)
    chapters.value = detail.chapters ?? []
    const empty = chapters.value.find((c) => c.questionCount === 0)
    chapterId.value = empty?.id ?? chapters.value[0]?.id ?? null
  } catch {
    chapters.value = []
  } finally {
    chaptersLoading.value = false
  }
}

/** 是否用 AI 生成解析（随上传请求一起发，后端据此决定要不要跑 AI 阶段） */
const aiParse = ref(false)

/** 格式要求弹窗（上传前和导入失败后都能打开） */
const formatGuideVisible = ref(false)

/* ── 文件校验 ── */
function validate(f: UploadRawFile): boolean {
  const ext = f.name.split('.').pop()?.toLowerCase() ?? ''
  if (!ALLOWED.includes(ext)) {
    ElMessage.error('仅支持 DOCX / PDF / TXT 文件')
    return false
  }
  if (f.size > MAX_SIZE) {
    ElMessage.error('文件大小不能超过 20MB')
    return false
  }
  return true
}

function onFileChange(f: UploadFile, files: UploadFiles) {
  if (!validate(f.raw!)) {
    uploadRef.value?.clearFiles()
    file.value = null
    return
  }
  if (files.length > 1) uploadRef.value?.clearFiles()
  file.value = f.raw!
  if (!bankName.value) bankName.value = f.name.replace(/\.[^.]+$/, '')
}

function onFileExceed(files: File[]) {
  uploadRef.value?.clearFiles()
  const f = files[0] as UploadRawFile
  if (validate(f)) {
    file.value = f
    if (!bankName.value) bankName.value = f.name.replace(/\.[^.]+$/, '')
  }
}

/* ── 提交：空闲则立刻开跑，忙则进队列（由 store 统一决定） ── */
function startImport() {
  if (!file.value) return

  const append = importMode.value === 'APPEND'
  if (append) {
    if (targetBankId.value == null) {
      ElMessage.warning('请选择要追加到的目标题库')
      return
    }
    if (chapterMode.value === 'EXISTING' && chapterId.value == null) {
      ElMessage.warning('请选择要导入的章节')
      return
    }
    if (chapterMode.value === 'CUSTOM' && !chapterName.value.trim()) {
      ElMessage.warning('请填写新章节的名称')
      return
    }
  }

  const targetBank = append ? bankStore.banks.find((b) => b.id === targetBankId.value) : undefined

  imp.start({
    file: file.value,
    // 追加上传时用目标题库名做任务显示名；后端在追加模式下也不使用它新建题库
    bankName: append ? targetBank?.name : bankName.value,
    aiParse: aiParse.value,
    targetBankId: append ? targetBankId.value ?? undefined : undefined,
    chapterMode: append ? chapterMode.value : undefined,
    chapterId: append && chapterMode.value === 'EXISTING' ? chapterId.value ?? undefined : undefined,
    chapterName: append && chapterMode.value === 'CUSTOM' ? chapterName.value.trim() : undefined
  })

  // 任务已交给 store，这里清空表单方便接着选下一个
  file.value = null
  bankName.value = ''
  chapterName.value = ''
  uploadRef.value?.clearFiles()
}

/** 关闭当前结果卡片，回到干净的导入表单 */
function dismiss() {
  imp.dismiss()
}

/* ── 阶段文案：上传 → 解析文档 → 识别题目 → AI 解析入库 ── */
const stageText = computed(() => {
  const a = active.value
  if (!a) return ''
  switch (a.status) {
    case 'UPLOADING':
      return `正在上传文件 ${a.uploadPercent}%…`
    case 'QUEUED':
      return '排队等待中…'
    case 'PENDING':
      return '排队等待解析…'
    case 'PARSING':
      return '解析文档 → 识别题目…'
    case 'AI_FORMATTING':
      return 'AI 整理格式中（文件排版较乱，正转成标准格式）…'
    case 'AI_PROCESSING':
      return 'AI 解析入库中…'
    default:
      return '处理中…'
  }
})
</script>

<style scoped>
.bank-import-view {
  max-width: 720px;
  margin: 0 auto;
}
.progress-card {
  margin-bottom: var(--space-5);
}
.upload-area :deep(.el-upload) {
  width: 100%;
}
.upload-area :deep(.el-upload-dragger) {
  width: 100%;
  padding: var(--space-7) var(--space-5);
}
.upload-icon {
  color: var(--primary-soft);
  margin-bottom: var(--space-3);
}
.upload-hint {
  margin-top: var(--space-2);
  font-size: 13px;
  color: var(--text-muted);
}
.format-tip {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: var(--space-3);
  font-size: 13px;
  color: var(--text-muted);
}
.link-btn {
  padding: 0;
  border: none;
  background: none;
  font-size: 13px;
  color: var(--primary);
  text-decoration: underline;
  text-underline-offset: 2px;
  cursor: pointer;
  transition: var(--transition);
}
.link-btn:hover {
  color: var(--primary-hover);
}
.form-rows {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  margin: var(--space-5) 0;
}
.form-label {
  display: block;
  font-weight: 600;
  font-size: 14px;
  margin-bottom: var(--space-2);
}
.form-actions {
  display: flex;
  justify-content: flex-end;
  gap: var(--space-3);
}

.progress-head {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin-bottom: var(--space-5);
  color: var(--primary-soft);
}
.progress-file {
  display: flex;
  flex-direction: column;
}
.file-name {
  font-weight: 600;
  color: var(--text-main);
}
.file-size {
  font-size: 13px;
  color: var(--text-muted);
}
.progress-bar {
  margin-bottom: var(--space-4);
}
.stage-line {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  color: var(--text-sub);
  font-size: 14px;
}

/* ── 排队列表 ── */
.queue-list {
  margin-top: var(--space-5);
  padding-top: var(--space-4);
  border-top: 1px solid var(--glass-line);
}
.queue-head {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-sub);
  margin-bottom: var(--space-3);
}
.queue-item {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-2) 0;
  font-size: 13px;
  color: var(--text-sub);
}
.queue-icon {
  flex-shrink: 0;
  color: var(--text-muted);
}
.queue-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.queue-size {
  flex-shrink: 0;
  color: var(--text-muted);
}

.result-block {
  text-align: center;
  padding: var(--space-5) 0;
}
/* 结果图标：粉彩渐变圆底 + 线性图标（替代 emoji） */
.result-figure {
  width: 72px;
  height: 72px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  margin: 0 auto var(--space-3);
  border: 1px solid var(--glass-line);
  box-shadow: var(--shadow-sm), var(--rim-light);
  animation: float 6s ease-in-out infinite;
}
.result-figure.success {
  background: linear-gradient(135deg, color-mix(in srgb, var(--mint) 80%, transparent), color-mix(in srgb, var(--blue-gray) 60%, transparent));
  color: var(--success);
}
.result-figure.failed {
  background: linear-gradient(135deg, color-mix(in srgb, var(--error-bg) 85%, transparent), color-mix(in srgb, var(--sakura) 55%, transparent));
  color: var(--error);
}
.error-msg {
  color: var(--error);
  margin: var(--space-2) 0;
}
.result-actions {
  display: flex;
  justify-content: center;
  gap: var(--space-3);
  margin-top: var(--space-5);
}

/* ── 追加导入的表单细节（v1.0.7） ── */
.w-full {
  width: 100%;
}
.opt-meta {
  float: right;
  margin-left: var(--space-3);
  color: var(--text-muted);
  font-size: 12px;
}
.field-hint {
  margin-top: var(--space-2);
  font-size: 12px;
}
</style>
