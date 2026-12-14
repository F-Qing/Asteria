import { defineStore } from 'pinia'
import { ElMessage, ElNotification } from 'element-plus'
import { getImportTask, importBank } from '@/api/bank'
import { useBankStore } from '@/stores/bank'
import type { ImportChapterMode, ImportTask, ImportTaskCreated, UploadStatus } from '@/types'

/* ============================================================
   导入任务 Store —— 「切页不丢 / 刷新可恢复」的唯一状态源

   之前任务状态放在 BankImportView 的组件 ref 里：切到别的菜单，组件卸载，
   状态和轮询一起没了，用户回来只能重传（同一份文件被导入两次）。

   后端本来就是异步的（上传只创建任务，解析/入库在服务端独立线程里跑），
   所以这里要做的只是把「状态 + 轮询」从页面组件提到全局：
     - 轮询定时器挂模块级 → 不受组件生命周期影响，切页照跑
     - taskId 落 localStorage → 刷新页面也能接着查
     - 有任务在跑时新提交的进队列，串行执行
   ============================================================ */

/** 后端状态 + 两个前端本地态（排队中 / 传输中） */
export type ImportJobStatus = UploadStatus | 'QUEUED' | 'UPLOADING'

export interface ImportJob {
  /** 后端任务 ID；上传请求尚未返回时为 null */
  taskId: string | null
  fileName: string
  fileSize: number
  /** 题库名：通知与结果文案用 */
  bankName: string
  status: ImportJobStatus
  /** 后端解析进度 0–100 */
  progress: number
  /** 文件传输进度 0–100（仅 UPLOADING 阶段有意义） */
  uploadPercent: number
  bankId: number | null
  totalCount: number
  errorMessage: string | null
  /** 最近一次更新时间：刷新后据此判断记录是否陈旧 */
  updatedAt: number
}

/** 待执行任务。含 File 对象，无法序列化，所以不持久化（刷新即失效） */
export interface PendingJob {
  file: File
  bankName: string
  aiParse: boolean
  /** 追加导入：目标题库 id（不传 = 新建题库） */
  targetBankId?: number
  /** 追加导入：章节方式 */
  chapterMode?: ImportChapterMode
  /** 追加导入：已有章节 id */
  chapterId?: number
  /** 追加导入：自定义/复用的章节名 */
  chapterName?: string
}

const STORAGE_KEY = 'asteria.import.active'
const POLL_INTERVAL = 1500
/** 连续轮询失败达到该次数，判定任务失联（网络持续异常 / 任务已过期） */
const MAX_POLL_FAILURES = 8
/** 终态记录在刷新后保留多久，超过视为陈旧丢弃，免得每次开应用都弹旧结果 */
const STALE_TERMINAL_MS = 5 * 60 * 1000

/* 定时器与失败计数放模块级：不被 Pinia 响应式包裹，也天然脱离组件生命周期。
   同一时刻只跑一个任务，所以单例足够。 */
let pollTimer: ReturnType<typeof setTimeout> | null = null
let pollFailures = 0

function isTerminal(status: ImportJobStatus): boolean {
  return status === 'SUCCESS' || status === 'FAILED'
}

function loadPersisted(): ImportJob | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) return null
    const job = JSON.parse(raw) as ImportJob
    if (!job || typeof job !== 'object' || !job.fileName || !job.status) return null
    return job
  } catch {
    return null
  }
}

export const useImportTaskStore = defineStore('importTask', {
  state: () => ({
    /** 当前任务：正在跑，或刚结束、等用户确认结果 */
    active: null as ImportJob | null,
    /** 排队等待的任务（当前有任务在跑时，新提交的排这里） */
    queue: [] as PendingJob[]
  }),

  getters: {
    /** 是否有任务在跑：决定按钮文案与是否排队 */
    busy: (state): boolean => !!state.active && !isTerminal(state.active.status),
    /** 队列长度 */
    queuedCount: (state): number => state.queue.length,
    /** 进度条百分比：上传阶段看传输进度，之后看解析进度 */
    percent: (state): number => {
      const a = state.active
      if (!a) return 0
      return a.status === 'UPLOADING' ? a.uploadPercent : a.progress
    }
  },

  actions: {
    /* ── 提交：空闲就立刻跑，忙就排队 ── */
    start(form: {
      file: File
      bankName?: string
      aiParse?: boolean
      targetBankId?: number
      chapterMode?: ImportChapterMode
      chapterId?: number
      chapterName?: string
    }) {
      const job: PendingJob = {
        file: form.file,
        bankName: form.bankName?.trim() || form.file.name.replace(/\.[^.]+$/, ''),
        aiParse: form.aiParse ?? false,
        targetBankId: form.targetBankId,
        chapterMode: form.chapterMode,
        chapterId: form.chapterId,
        chapterName: form.chapterName?.trim() || undefined
      }
      if (this.busy) {
        this.queue.push(job)
        ElMessage.success(`已加入队列，前面还有 ${this.queue.length} 个任务`)
        return
      }
      void this.runJob(job)
    },

    /* ── 执行一个任务：上传拿 taskId → 开始轮询 ── */
    async runJob(job: PendingJob) {
      this.active = {
        taskId: null,
        fileName: job.file.name,
        fileSize: job.file.size,
        bankName: job.bankName,
        status: 'UPLOADING',
        progress: 0,
        uploadPercent: 0,
        bankId: null,
        totalCount: 0,
        errorMessage: null,
        updatedAt: Date.now()
      }
      this.persist()

      let created: ImportTaskCreated
      try {
        created = await importBank(
          {
            file: job.file,
            bankName: job.bankName,
            aiParse: job.aiParse,
            targetBankId: job.targetBankId,
            chapterMode: job.chapterMode,
            chapterId: job.chapterId,
            chapterName: job.chapterName
          },
          (percent) => {
            // 状态在 store 上，组件卸没卸载都一样能更新
            if (this.active && this.active.status === 'UPLOADING') {
              this.active.uploadPercent = percent
              this.active.updatedAt = Date.now()
            }
          }
        )
      } catch {
        // 失败提示由 request 层统一给出，这里只落状态
        this.settle(false, '文件上传失败，请重试')
        return
      }

      const target = this.active
      if (!target) return
      target.taskId = created.taskId
      target.status = created.status
      target.uploadPercent = 100
      target.updatedAt = Date.now()
      this.persist()
      this.beginPolling()
    },

    /* ── 轮询进度（定时器在模块级，切页不受影响） ── */
    beginPolling() {
      this.stopPolling()
      pollFailures = 0

      const tick = async () => {
        const cur = this.active
        if (!cur || !cur.taskId || isTerminal(cur.status)) return

        try {
          const task = await getImportTask(cur.taskId)
          // 期间任务被替换/关闭，则丢弃这次结果
          if (this.active?.taskId !== cur.taskId) return
          pollFailures = 0
          this.applyTask(task)
          if (isTerminal(task.status)) return
        } catch {
          if (this.active?.taskId !== cur.taskId) return
          pollFailures += 1
          if (pollFailures >= MAX_POLL_FAILURES) {
            this.settle(false, '获取导入进度失败，任务可能已失效')
            return
          }
        }
        pollTimer = setTimeout(tick, POLL_INTERVAL)
      }

      pollTimer = setTimeout(tick, POLL_INTERVAL)
    },

    stopPolling() {
      if (pollTimer) {
        clearTimeout(pollTimer)
        pollTimer = null
      }
    },

    /* ── 把一次轮询结果写回状态；到终态则通知并收尾 ── */
    applyTask(task: ImportTask) {
      const a = this.active
      if (!a) return

      a.status = task.status
      a.progress = task.progress ?? 0
      a.bankId = task.bankId ?? null
      a.totalCount = task.totalCount ?? 0
      a.errorMessage = task.errorMessage ?? null
      if (task.fileName) a.fileName = task.fileName
      if (task.fileSize) a.fileSize = task.fileSize
      a.updatedAt = Date.now()
      this.persist()

      if (!isTerminal(task.status)) return

      // 终态：刷新题库缓存；再发通知（用户可能已经不在导入页，浮层也未必在看）
      useBankStore().fetchBanks({}, true)
      if (task.status === 'SUCCESS') {
        ElNotification({
          title: '导入完成',
          message: `《${a.bankName || a.fileName}》共识别 ${a.totalCount} 道题`,
          type: 'success',
          duration: 6000
        })
      } else {
        ElNotification({
          title: '导入失败',
          message: a.errorMessage || '文件解析失败，请检查文件内容',
          type: 'error',
          duration: 8000
        })
      }
      this.settle(task.status === 'SUCCESS')
    },

    /* ── 结束当前任务：落状态 → 队列非空则立刻跑下一个 ── */
    settle(ok: boolean, errorMessage?: string) {
      const a = this.active
      if (!a) return
      if (!ok) {
        a.status = 'FAILED'
        a.errorMessage = errorMessage || a.errorMessage || '导入失败'
      }
      a.updatedAt = Date.now()
      this.stopPolling()
      this.persist()

      const next = this.queue.shift()
      if (next) void this.runJob(next)
    },

    /* ── 用户关闭当前任务记录（终态时由浮层/导入页触发） ── */
    dismiss() {
      this.stopPolling()
      this.active = null
      this.persist()
    },

    /** 清空排队（不影响正在跑的任务） */
    clearQueue() {
      this.queue = []
    },

    /* ── 启动恢复：刷新页面后把没跑完的任务接回来 ── */
    resume() {
      if (this.active) return
      const saved = loadPersisted()
      if (!saved) return

      // 终态且已陈旧 → 丢掉，免得每次开应用都看到旧结果
      if (isTerminal(saved.status) && Date.now() - saved.updatedAt > STALE_TERMINAL_MS) {
        this.clearStorage()
        return
      }
      // 上传阶段被刷新打断：任务根本没建成功，明确告知而不是静默丢弃
      if (!saved.taskId) {
        this.active = {
          ...saved,
          status: 'FAILED',
          errorMessage: '上次上传被刷新中断，请重新上传'
        }
        this.persist()
        return
      }

      this.active = saved
      if (!isTerminal(saved.status)) this.beginPolling()
    },

    /* ── 持久化 ── */
    persist() {
      try {
        if (this.active) {
          localStorage.setItem(STORAGE_KEY, JSON.stringify(this.active))
        } else {
          localStorage.removeItem(STORAGE_KEY)
        }
      } catch {
        /* 隐私模式 / 配额写满：忽略，退化成纯内存 */
      }
    },

    clearStorage() {
      try {
        localStorage.removeItem(STORAGE_KEY)
      } catch {
        /* 忽略 */
      }
    }
  }
})
