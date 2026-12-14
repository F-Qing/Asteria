import { del, get, post, upload } from './request'
import type {
  Bank,
  BankAiParseStatus,
  BankDetail,
  BankQuery,
  ImportChapterMode,
  ImportTask,
  ImportTaskCreated,
  PageData
} from '@/types'

/** GET /banks — 题库列表 */
export function listBanks(query: BankQuery = {}): Promise<PageData<Bank>> {
  return get<PageData<Bank>>('/banks', { page: 1, pageSize: 100, ...query } as Record<string, unknown>)
}

/** GET /banks/{id} — 题库详情（含章节、错题数） */
export function getBank(id: number): Promise<BankDetail> {
  return get<BankDetail>(`/banks/${id}`)
}

/** DELETE /banks/{id} — 删除题库（级联，保留聊天会话） */
export function deleteBank(id: number): Promise<null> {
  return del<null>(`/banks/${id}`)
}

/** POST /banks/import — 上传文件创建导入任务（multipart）
 *  onProgress 透传文件传输百分比（0–100），用于上传阶段进度条
 *
 *  追加导入（v1.0.7）：传 targetBankId + chapterMode 时，后端不再新建题库，
 *  而是把文件里的题目全部导入到目标题库的指定章节。 */
export function importBank(
  form: {
    file: File
    bankName?: string
    aiParse?: boolean
    targetBankId?: number
    chapterMode?: ImportChapterMode
    chapterId?: number
    chapterName?: string
  },
  onProgress?: (percent: number) => void
): Promise<ImportTaskCreated> {
  const fd = new FormData()
  fd.append('file', form.file)
  if (form.bankName) fd.append('bankName', form.bankName)
  fd.append('aiParse', String(form.aiParse ?? false))
  if (form.targetBankId != null) {
    fd.append('targetBankId', String(form.targetBankId))
    fd.append('chapterMode', form.chapterMode ?? 'EXISTING')
    if (form.chapterId != null) fd.append('chapterId', String(form.chapterId))
    if (form.chapterName) fd.append('chapterName', form.chapterName)
  }
  return upload<ImportTaskCreated>('/banks/import', fd, onProgress)
}

/** GET /banks/import/{taskId} — 导入进度（前端 1.5s 轮询） */
export function getImportTask(taskId: string): Promise<ImportTask> {
  return get<ImportTask>(`/banks/import/${taskId}`)
}

/* ── 题库内 AI 解析（v1.0.7） ── */

/** POST /banks/{id}/ai-parse — 对题库里未解析/失败的题批量补解析（需要 X-AI-* 头） */
export function startBankAiParse(bankId: number): Promise<BankAiParseStatus> {
  return post<BankAiParseStatus>(`/banks/${bankId}/ai-parse`, {})
}

/** GET /banks/{id}/ai-parse — 查询题库内 AI 解析状态与实时计数 */
export function getBankAiParseStatus(bankId: number): Promise<BankAiParseStatus> {
  return get<BankAiParseStatus>(`/banks/${bankId}/ai-parse`)
}
