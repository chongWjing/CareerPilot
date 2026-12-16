import type {
  AdminDocument,
  AdminQuestion,
  AdminRoleSummary,
  AdminUser,
  AgentEventItem,
  AgentRunDetail,
  AgentRunSummary,
  CreateQuestionPayload,
  EvaluationMetricRow,
  EvaluationSection,
  EvaluationsPayload,
  ImportBatch,
  KnowledgeHit,
  KnowledgeSearchMeta,
  LearningResourceDetail,
  LoginResponse,
  QuestionOption,
  ResourceCitationItem,
  RetrievalMode,
  RubricItem,
  SkillOption,
} from './types';

const TOKEN_STORAGE_KEY = 'careerpilot_admin_token';

let memoryToken: string | null = null;
let unauthorizedHandler: (() => void) | null = null;

export class ApiError extends Error {
  readonly status: number;
  readonly code?: string;

  constructor(status: number, message: string, code?: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
  }
}

export function setUnauthorizedHandler(handler: (() => void) | null): void {
  unauthorizedHandler = handler;
}

export function getStoredToken(): string | null {
  if (memoryToken) return memoryToken;
  try {
    const stored = window.sessionStorage.getItem(TOKEN_STORAGE_KEY);
    if (stored) {
      memoryToken = stored;
      return stored;
    }
  } catch {
    // Ignore storage access errors in restricted browsers.
  }
  return null;
}

export function setStoredToken(token: string | null): void {
  memoryToken = token;
  try {
    if (token) {
      window.sessionStorage.setItem(TOKEN_STORAGE_KEY, token);
    } else {
      window.sessionStorage.removeItem(TOKEN_STORAGE_KEY);
    }
  } catch {
    // Ignore storage access errors in restricted browsers.
  }
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

function asString(value: unknown, fallback = ''): string {
  if (typeof value === 'string') return value;
  if (typeof value === 'number' || typeof value === 'boolean') return String(value);
  return fallback;
}

function asOptionalString(value: unknown): string | null {
  if (value === null || value === undefined) return null;
  const text = asString(value).trim();
  return text ? text : null;
}

function asNumber(value: unknown, fallback = 0): number {
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value === 'string' && value.trim()) {
    const parsed = Number(value);
    if (Number.isFinite(parsed)) return parsed;
  }
  return fallback;
}

function asBoolean(value: unknown, fallback = false): boolean {
  if (typeof value === 'boolean') return value;
  return fallback;
}

function extractErrorDetail(body: unknown, status: number): { message: string; code?: string } {
  const record = asRecord(body);
  const code = record && typeof record.code === 'string' ? record.code : undefined;

  if (record) {
    if (typeof record.message === 'string' && record.message.trim()) {
      return { message: record.message.trim(), code };
    }
    if (typeof record.detail === 'string' && record.detail.trim()) {
      return { message: record.detail.trim(), code };
    }
    if (Array.isArray(record.detail)) {
      const messages = record.detail
        .map((item) => {
          const itemRecord = asRecord(item);
          return itemRecord && typeof itemRecord.msg === 'string' ? itemRecord.msg : '';
        })
        .filter(Boolean);
      if (messages.length > 0) {
        return { message: messages.join('；'), code };
      }
    }
  }

  if (status === 401) return { message: '登录状态已失效或账号密码不正确', code };
  if (status === 403) return { message: '当前账号无管理员权限', code };
  if (status === 404) return { message: '请求的资源不存在', code };
  if (status === 409) return { message: '操作与当前资源状态冲突', code };
  if (status === 422) return { message: '提交的数据格式有误，请检查后重试', code };
  if (status >= 500) return { message: '后端服务暂不可用，请稍后重试', code };
  return { message: `请求失败（HTTP ${status}）`, code };
}

interface RequestOptions extends Omit<RequestInit, 'headers'> {
  headers?: Record<string, string>;
  timeoutMs?: number;
  skipAuthRedirect?: boolean;
}

async function apiRequest<T>(url: string, options: RequestOptions = {}): Promise<T> {
  const { headers = {}, timeoutMs = 15000, skipAuthRedirect = false, signal, ...rest } = options;
  const requestHeaders: Record<string, string> = {
    Accept: 'application/json',
    ...headers,
  };
  const token = getStoredToken();
  if (token && !requestHeaders.Authorization) {
    requestHeaders.Authorization = `Bearer ${token}`;
  }

  const timeoutSignal = AbortSignal.timeout(timeoutMs);
  const mergedSignal = signal ? AbortSignal.any([signal, timeoutSignal]) : timeoutSignal;

  let response: Response;
  try {
    response = await fetch(url, {
      ...rest,
      headers: requestHeaders,
      credentials: 'include',
      signal: mergedSignal,
    });
  } catch (err) {
    if (signal?.aborted) throw err;
    if (err instanceof DOMException && err.name === 'TimeoutError') {
      throw new ApiError(0, '请求超时，请检查后端服务状态后重试');
    }
    throw new ApiError(0, '无法连接到服务端，请确认 API 代理与后端服务已启动');
  }

  let parsedBody: unknown = null;
  if (response.status !== 204) {
    const contentType = response.headers.get('content-type') || '';
    if (contentType.includes('application/json')) {
      try {
        parsedBody = await response.json();
      } catch {
        parsedBody = null;
      }
    } else {
      const text = await response.text().catch(() => '');
      if (text) {
        try {
          parsedBody = JSON.parse(text);
        } catch {
          parsedBody = { message: text };
        }
      }
    }
  }

  if (!response.ok) {
    if (response.status === 401 && !skipAuthRedirect) {
      setStoredToken(null);
      unauthorizedHandler?.();
    }
    const { message, code } = extractErrorDetail(parsedBody, response.status);
    throw new ApiError(response.status, message, code);
  }

  return parsedBody as T;
}

function unwrapArray(payload: unknown, keys: string[]): unknown[] {
  if (Array.isArray(payload)) return payload;
  const record = asRecord(payload);
  if (!record) return [];
  for (const key of keys) {
    if (Array.isArray(record[key])) return record[key] as unknown[];
  }
  return [];
}

export async function checkHealthReady(signal?: AbortSignal): Promise<boolean> {
  const data = await apiRequest<unknown>('/api/v1/health/ready', {
    method: 'GET',
    timeoutMs: 5000,
    skipAuthRedirect: true,
    signal,
  });
  const record = asRecord(data);
  return record?.status === 'ok';
}

export async function fetchAdminMe(signal?: AbortSignal): Promise<AdminUser> {
  const data = await apiRequest<unknown>('/api/v1/admin/me', {
    method: 'GET',
    skipAuthRedirect: true,
    signal,
  });
  const record = asRecord(data);
  const nested = asRecord(record?.user) ?? record;
  const email = asString(nested?.email);
  const accountRole = asString(nested?.account_role, 'admin');
  if (!email) {
    throw new ApiError(401, '未检测到有效的管理员登录会话');
  }
  return {
    id: asOptionalString(nested?.id ?? nested?.user_id) ?? undefined,
    email,
    account_role: accountRole,
  };
}

export async function loginAdmin(email: string, password: string): Promise<AdminUser> {
  const data = await apiRequest<LoginResponse>('/api/v1/admin/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ email: email.trim(), password }),
    skipAuthRedirect: true,
  });
  if (typeof data?.access_token === 'string' && data.access_token.trim()) {
    setStoredToken(data.access_token.trim());
  }
  try {
    return await fetchAdminMe();
  } catch (err) {
    const fallbackEmail = data?.user?.email || data?.email;
    const fallbackRole = data?.user?.account_role || data?.account_role || 'admin';
    if (fallbackEmail) {
      return { email: fallbackEmail, account_role: fallbackRole };
    }
    throw err;
  }
}

export async function logoutAdmin(): Promise<void> {
  try {
    await apiRequest<void>('/api/v1/admin/auth/logout', {
      method: 'POST',
      skipAuthRedirect: true,
    });
  } finally {
    setStoredToken(null);
  }
}

function normalizeSkill(raw: unknown): SkillOption {
  const r = asRecord(raw) ?? {};
  return {
    id: asString(r.id ?? r.skill_id),
    name: asString(r.name ?? r.skill_name ?? r.id),
    weight: r.weight !== undefined ? asNumber(r.weight) : undefined,
    target_mastery: r.target_mastery !== undefined ? asNumber(r.target_mastery) : undefined,
  };
}

export async function fetchAdminRoles(signal?: AbortSignal): Promise<AdminRoleSummary[]> {
  const data = await apiRequest<unknown>('/api/v1/admin/roles', { method: 'GET', signal });
  return unwrapArray(data, ['items', 'roles']).map((item) => {
    const r = asRecord(item) ?? {};
    const skills = Array.isArray(r.skills) ? r.skills.map(normalizeSkill) : undefined;
    const id = asString(r.id ?? r.role_id);
    return {
      id,
      name: asString(r.name ?? r.role_name, id),
      skill_count: asNumber(r.skill_count ?? r.skills_count ?? skills?.length, 0),
      document_count: asNumber(
        r.document_count ?? r.documents_count ?? r.active_document_count ?? r.doc_count,
        0,
      ),
      active_document_count:
        r.active_document_count !== undefined ? asNumber(r.active_document_count, 0) : undefined,
      chunk_count:
        r.chunk_count !== undefined || r.chunks_count !== undefined
          ? asNumber(r.chunk_count ?? r.chunks_count, 0)
          : undefined,
      question_count: asNumber(r.question_count ?? r.questions_count, 0),
      approved_question_count:
        r.approved_question_count !== undefined ? asNumber(r.approved_question_count) : undefined,
      draft_question_count:
        r.draft_question_count !== undefined
          ? asNumber(r.draft_question_count)
          : r.pending_question_count !== undefined
            ? asNumber(r.pending_question_count)
            : undefined,
      pending_question_count:
        r.pending_question_count !== undefined
          ? asNumber(r.pending_question_count)
          : r.draft_question_count !== undefined
            ? asNumber(r.draft_question_count)
            : undefined,
      pending_case_review_count:
        r.pending_case_review_count !== undefined ? asNumber(r.pending_case_review_count, 0) : undefined,
      skills,
    };
  });
}

export async function fetchPublicRoles(signal?: AbortSignal): Promise<AdminRoleSummary[]> {
  const data = await apiRequest<unknown>('/api/v1/roles', { method: 'GET', signal });
  return unwrapArray(data, ['items', 'roles']).map((item) => {
    const r = asRecord(item) ?? {};
    const id = asString(r.id);
    return {
      id,
      name: asString(r.name, id),
      skill_count: 0,
      document_count: 0,
      question_count: 0,
    };
  });
}

export async function fetchRoleSkills(roleId: string, signal?: AbortSignal): Promise<SkillOption[]> {
  const data = await apiRequest<unknown>(`/api/v1/roles/${encodeURIComponent(roleId)}/skills`, {
    method: 'GET',
    signal,
  });
  return unwrapArray(data, ['items', 'skills']).map(normalizeSkill);
}

export async function fetchAdminDocuments(
  roleId?: string,
  signal?: AbortSignal,
): Promise<AdminDocument[]> {
  const params = new URLSearchParams();
  if (roleId) params.set('role_id', roleId);
  const qs = params.toString();
  const data = await apiRequest<unknown>(`/api/v1/admin/documents${qs ? `?${qs}` : ''}`, {
    method: 'GET',
    signal,
  });
  return unwrapArray(data, ['items', 'documents']).map((item) => {
    const r = asRecord(item) ?? {};
    return {
      id: (r.id as number | string) ?? asString(r.document_id),
      role_id: asString(r.role_id),
      role_name: asOptionalString(r.role_name) ?? undefined,
      source_path: asString(r.source_path),
      title: asString(r.title),
      content_sha256: asString(r.content_sha256),
      active: asBoolean(r.active, true),
      chunk_count: asNumber(r.chunk_count ?? r.chunks_count, 0),
      vectorized_count: asNumber(r.vectorized_count ?? r.embedded_count, 0),
      created_at: asOptionalString(r.created_at),
    };
  });
}

export async function fetchAdminImports(
  roleId?: string,
  signal?: AbortSignal,
): Promise<ImportBatch[]> {
  const params = new URLSearchParams();
  if (roleId) params.set('role_id', roleId);
  const qs = params.toString();
  const data = await apiRequest<unknown>(`/api/v1/admin/imports${qs ? `?${qs}` : ''}`, {
    method: 'GET',
    signal,
  });
  return unwrapArray(data, ['items', 'imports', 'batches']).map((item) => {
    const r = asRecord(item) ?? {};
    return {
      id: asString(r.id ?? r.batch_id),
      role_id: asString(r.role_id),
      source_name: asString(r.source_name),
      source_type: asString(r.source_type),
      status: asString(r.status, 'unknown'),
      doc_count: asNumber(r.doc_count, 0),
      chunk_count: asNumber(r.chunk_count, 0),
      vectorized_count: asNumber(r.vectorized_count, 0),
      error_detail: asOptionalString(r.error_detail),
      created_at: asString(r.created_at),
      finished_at: asOptionalString(r.finished_at),
    };
  });
}

export async function uploadAdminDocument(payload: {
  roleId: string;
  title: string;
  file: File;
}): Promise<Record<string, unknown>> {
  const form = new FormData();
  form.append('role_id', payload.roleId);
  form.append('title', payload.title.trim());
  form.append('file', payload.file);

  const data = await apiRequest<unknown>('/api/v1/admin/documents/upload', {
    method: 'POST',
    body: form,
    timeoutMs: 60000,
  });
  return asRecord(data) ?? {};
}

function normalizeHits(items: unknown[]): KnowledgeHit[] {
  return items.map((item) => {
    const r = asRecord(item) ?? {};
    return {
      chunk_id: asNumber(r.chunk_id, 0),
      document_id: r.document_id !== undefined ? asNumber(r.document_id) : undefined,
      source_path: asString(r.source_path),
      content_sha256: asOptionalString(r.content_sha256) ?? undefined,
      title: asString(r.title),
      heading: asString(r.heading),
      start_line: asNumber(r.start_line, 1),
      text: asString(r.text),
      score: r.score !== undefined ? asNumber(r.score) : undefined,
    };
  });
}

export async function searchRoleKnowledge(
  roleId: string,
  query: string,
  mode: RetrievalMode,
  signal?: AbortSignal,
): Promise<KnowledgeSearchMeta> {
  const params = new URLSearchParams({
    q: query,
    limit: '10',
    mode,
  });
  const encodedRole = encodeURIComponent(roleId);

  try {
    const metaPayload = await apiRequest<unknown>(
      `/api/v1/roles/${encodedRole}/knowledge/search/meta?${params}`,
      { method: 'GET', timeoutMs: 10000, signal },
    );
    const metaRecord = asRecord(metaPayload);
    if (metaRecord && Array.isArray(metaRecord.results)) {
      return {
        mode: asOptionalString(metaRecord.mode) ?? mode,
        active_branches:
          metaRecord.active_branches !== undefined
            ? asNumber(metaRecord.active_branches)
            : undefined,
        results: normalizeHits(metaRecord.results),
      };
    }
    return {
      mode,
      results: normalizeHits(unwrapArray(metaPayload, ['results', 'items'])),
    };
  } catch (err) {
    if (signal?.aborted) throw err;
    if (!(err instanceof ApiError) || err.status !== 404) {
      throw err;
    }
  }

  const listPayload = await apiRequest<unknown>(
    `/api/v1/roles/${encodedRole}/knowledge/search?${params}`,
    { method: 'GET', timeoutMs: 10000, signal },
  );
  const record = asRecord(listPayload);
  if (record && Array.isArray(record.results)) {
    return {
      mode: asOptionalString(record.mode) ?? mode,
      active_branches:
        record.active_branches !== undefined ? asNumber(record.active_branches) : undefined,
      results: normalizeHits(record.results),
    };
  }
  return {
    mode: asOptionalString(record?.mode) ?? (mode === 'auto' ? undefined : mode),
    results: normalizeHits(unwrapArray(listPayload, ['results', 'items'])),
  };
}

function normalizeQuestion(raw: unknown): AdminQuestion {
  const r = asRecord(raw) ?? {};
  const rawOptions = Array.isArray(r.options) ? r.options : null;
  const options: QuestionOption[] | null = rawOptions
    ? rawOptions.map((opt, idx) => {
        const o = asRecord(opt) ?? {};
        return {
          id: asString(o.id, String.fromCharCode(65 + idx)),
          text: asString(o.text ?? o.label),
        };
      })
    : null;

  const rawRubric = Array.isArray(r.rubric) ? r.rubric : null;
  const rubric: RubricItem[] | null = rawRubric
    ? rawRubric.map((item) => {
        const rb = asRecord(item) ?? {};
        return {
          criterion: asString(rb.criterion),
          max_score: asNumber(rb.max_score, 0),
          guidance: asString(rb.guidance),
        };
      })
    : null;

  return {
    id: asString(r.id),
    role_id: asString(r.role_id),
    skill_id: asString(r.skill_id),
    skill_name: asOptionalString(r.skill_name) ?? undefined,
    question_type: asString(r.question_type, 'mcq'),
    difficulty: asString(r.difficulty, 'medium'),
    prompt: asString(r.prompt),
    options,
    correct_option_id: asOptionalString(r.correct_option_id),
    rubric,
    explanation: asString(r.explanation),
    source_path: asOptionalString(r.source_path),
    error_tags: (r.error_tags as Record<string, string> | string[] | null) ?? null,
    review_status: asString(r.review_status, 'draft'),
    created_at: asOptionalString(r.created_at),
  };
}

export async function fetchAdminQuestions(
  filters: { roleId?: string; questionType?: string; reviewStatus?: string },
  signal?: AbortSignal,
): Promise<AdminQuestion[]> {
  const params = new URLSearchParams();
  if (filters.roleId) params.set('role_id', filters.roleId);
  if (filters.questionType) params.set('question_type', filters.questionType);
  if (filters.reviewStatus) params.set('review_status', filters.reviewStatus);
  const qs = params.toString();
  const data = await apiRequest<unknown>(`/api/v1/admin/questions${qs ? `?${qs}` : ''}`, {
    method: 'GET',
    signal,
  });
  return unwrapArray(data, ['items', 'questions']).map(normalizeQuestion);
}

export async function createAdminQuestion(payload: CreateQuestionPayload): Promise<AdminQuestion> {
  const data = await apiRequest<unknown>('/api/v1/admin/questions', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
  });
  const record = asRecord(data);
  return normalizeQuestion(record?.question ?? data);
}

export async function reviewAdminQuestion(
  questionId: string,
  reviewStatus: 'approved' | 'rejected' | 'draft',
): Promise<{ id?: string; review_status: string }> {
  const data = await apiRequest<unknown>(
    `/api/v1/admin/questions/${encodeURIComponent(questionId)}`,
    {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ review_status: reviewStatus }),
    },
  );
  const record = asRecord(data);
  const nested = asRecord(record?.question) ?? record;
  return {
    id: asOptionalString(nested?.id) ?? undefined,
    review_status: asString(nested?.review_status, reviewStatus),
  };
}

function normalizeRunSummary(raw: unknown): AgentRunSummary {
  const r = asRecord(raw) ?? {};
  const resultSummary = asRecord(r.result_summary);
  return {
    id: asString(r.id ?? r.run_id),
    role_id: asString(r.role_id),
    task_id: asString(r.task_id),
    task_title: asOptionalString(r.task_title ?? resultSummary?.task_title),
    user_id: asOptionalString(r.user_id) ?? undefined,
    user_email: asOptionalString(r.user_email) ?? undefined,
    retry_of_run_id: asOptionalString(r.retry_of_run_id),
    status: asString(r.status, 'queued'),
    stage: asString(r.stage, '—'),
    rework_count: asNumber(r.rework_count, 0),
    result_summary: resultSummary,
    error_message: asOptionalString(r.error_message),
    resource_id: asOptionalString(r.resource_id ?? resultSummary?.resource_id),
    published: typeof r.published === 'boolean' ? r.published : null,
    manual_review_note: asOptionalString(r.manual_review_note),
    created_at: asString(r.created_at),
    updated_at: asString(r.updated_at ?? r.created_at),
  };
}

function normalizeEvent(raw: unknown): AgentEventItem {
  const r = asRecord(raw) ?? {};
  return {
    seq: asNumber(r.seq, 0),
    kind: asString(r.kind, 'progress'),
    stage: asString(r.stage),
    data: asRecord(r.data) ?? {},
    created_at: asString(r.created_at),
  };
}

function normalizeCitation(raw: unknown, idx: number): ResourceCitationItem {
  const r = asRecord(raw) ?? {};
  return {
    id: asOptionalString(r.id) ?? undefined,
    citation_index: asNumber(r.citation_index, idx + 1),
    chunk_id: r.chunk_id !== undefined && r.chunk_id !== null ? asNumber(r.chunk_id) : null,
    source_path: asString(r.source_path),
    title: asString(r.title),
    heading: asString(r.heading),
    start_line: asNumber(r.start_line, 1),
    snippet: asString(r.snippet),
  };
}

function normalizeResource(raw: unknown): LearningResourceDetail | null {
  const r = asRecord(raw);
  if (!r) return null;
  const citations = Array.isArray(r.citations)
    ? r.citations.map((item, idx) => normalizeCitation(item, idx))
    : undefined;
  return {
    id: asString(r.id ?? r.resource_id),
    title: asString(r.title, '未命名学习资源'),
    lecture_markdown: asOptionalString(r.lecture_markdown) ?? undefined,
    case_guide_markdown: asOptionalString(r.case_guide_markdown) ?? undefined,
    exercise_json: asRecord(r.exercise_json),
    review_report: asRecord(r.review_report),
    published: asBoolean(r.published, false),
    manual_review_note: asOptionalString(r.manual_review_note),
    created_at: asOptionalString(r.created_at) ?? undefined,
    citations,
  };
}

export async function fetchAdminRuns(
  filters: { roleId?: string; status?: string },
  signal?: AbortSignal,
): Promise<AgentRunSummary[]> {
  const params = new URLSearchParams();
  if (filters.roleId) params.set('role_id', filters.roleId);
  if (filters.status) params.set('status', filters.status);
  const qs = params.toString();
  const data = await apiRequest<unknown>(`/api/v1/admin/runs${qs ? `?${qs}` : ''}`, {
    method: 'GET',
    signal,
  });
  return unwrapArray(data, ['items', 'runs']).map(normalizeRunSummary);
}

export async function fetchAdminRunDetail(
  runId: string,
  signal?: AbortSignal,
): Promise<AgentRunDetail> {
  const data = await apiRequest<unknown>(`/api/v1/admin/runs/${encodeURIComponent(runId)}`, {
    method: 'GET',
    signal,
  });
  const record = asRecord(data) ?? {};
  const runRaw = asRecord(record.run) ?? record;
  const run = normalizeRunSummary(runRaw);

  const rawEvents = Array.isArray(record.agent_events)
    ? record.agent_events
    : Array.isArray(record.events)
      ? record.events
      : [];
  const events = rawEvents.map(normalizeEvent).sort((a, b) => a.seq - b.seq);

  const resource = normalizeResource(record.resource);
  const reviewReport =
    asRecord(record.review_report) ??
    resource?.review_report ??
    asRecord(run.result_summary?.review_report) ??
    null;

  const rawCitations = Array.isArray(record.citations)
    ? record.citations
    : resource?.citations ?? [];
  const citations = rawCitations.map((item, idx) => normalizeCitation(item, idx));

  return { run, events, resource, review_report: reviewReport, citations };
}

export async function submitRunReview(
  runId: string,
  action: 'approve' | 'reject',
  note: string,
): Promise<Record<string, unknown>> {
  const data = await apiRequest<unknown>(`/api/v1/admin/runs/${encodeURIComponent(runId)}/review`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ action, note: note.trim() }),
  });
  return asRecord(data) ?? {};
}

export interface CaseSubmission {
  id: string;
  role_id: string;
  submitted_at: string;
  skill_name: string | null;
  prompt: string;
  answer: string;
  result: {
    grading_mode: string;
    total_score: number;
    max_score: number;
    rubric_breakdown: Array<{ criterion: string; score: number; max_score: number; feedback: string }>;
    suggestions: string[];
    initial_assessment?: { total_score: number; grading_mode?: string | null } | null;
  };
}

export async function fetchCaseSubmissions(
  status: 'pending' | 'reviewed',
  offset: number,
  signal: AbortSignal,
  roleId?: string,
) {
  const query = new URLSearchParams({ status, offset: String(offset) });
  if (roleId?.trim()) query.set('role_id', roleId.trim());
  const data = await apiRequest<{ items: CaseSubmission[]; has_more: boolean }>(
    `/api/v1/admin/case-submissions?${query}`, { signal },
  );
  return {
    ...data,
    items: (data.items ?? []).map((item) => ({
      ...item,
      result: {
        ...item.result,
        rubric_breakdown: (item.result?.rubric_breakdown ?? []).map((row) => {
          const rec = row as Record<string, unknown>;
          const feedback = asString(rec.feedback).trim() || asString(rec.comment).trim();
          return { ...row, feedback };
        }),
      },
    })),
  };
}

export function submitCaseReview(id: string, scores: Array<{ score: number; feedback: string }>, note: string) {
  return apiRequest<CaseSubmission>(`/api/v1/admin/case-submissions/${encodeURIComponent(id)}/review`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ scores, note }),
  });
}

function normalizeMetricRows(rawSection: Record<string, unknown>): EvaluationMetricRow[] {
  const listCandidate =
    (Array.isArray(rawSection.methods) && rawSection.methods) ||
    (Array.isArray(rawSection.rows) && rawSection.rows) ||
    (Array.isArray(rawSection.results) && rawSection.results) ||
    (Array.isArray(rawSection.summary) && rawSection.summary) ||
    (Array.isArray(rawSection.variants) && rawSection.variants) ||
    null;

  if (listCandidate) {
    return listCandidate.map((item, idx) => {
      const r = asRecord(item) ?? {};
      const name = asString(
        r.method ?? r.mode ?? r.variant ?? r.name ?? r.label ?? r.strategy,
        `方案 ${idx + 1}`,
      );
      const nestedMetrics = asRecord(r.metrics);
      const metrics: Record<string, unknown> = nestedMetrics ? { ...nestedMetrics } : { ...r };
      delete metrics.method;
      delete metrics.mode;
      delete metrics.variant;
      delete metrics.name;
      delete metrics.label;
      delete metrics.strategy;
      return { name, metrics };
    });
  }

  const dictCandidate = asRecord(rawSection.methods ?? rawSection.summary ?? rawSection.metrics);
  if (dictCandidate) {
    const entries = Object.entries(dictCandidate);
    const hasNestedObjects = entries.some(([, val]) => asRecord(val) !== null);
    if (hasNestedObjects) {
      return entries
        .filter(([, val]) => asRecord(val) !== null)
        .map(([name, val]) => ({ name, metrics: asRecord(val) ?? {} }));
    }
    return [{ name: '评测汇总', metrics: dictCandidate }];
  }

  return [];
}

function normalizeEvaluationSection(
  raw: unknown,
  defaultTitle: string,
): EvaluationSection | null {
  const r = asRecord(raw);
  if (!r) return null;
  const status = asString(r.status, 'ok');
  const rows = normalizeMetricRows(r);
  const samplesRaw =
    (Array.isArray(r.samples) && r.samples) ||
    (Array.isArray(r.cases) && r.cases) ||
    (Array.isArray(r.per_query) && r.per_query) ||
    (Array.isArray(r.failures) && r.failures) ||
    [];
  const samples = samplesRaw.map((item) => asRecord(item) ?? { value: item });

  return {
    status: rows.length === 0 && samples.length === 0 && status === 'ok' ? 'not_run' : status,
    title: asString(r.title, defaultTitle),
    generated_at: asOptionalString(r.generated_at ?? r.run_at ?? r.updated_at),
    source_file: asOptionalString(r.source_file ?? r.path),
    summary_notes: asOptionalString(r.note ?? r.notes ?? r.message),
    rows,
    samples,
  };
}

function normalizeRunnerSection(
  report: Record<string, unknown>,
  kind: 'retrieval' | 'review',
): EvaluationSection | null {
  const section = asRecord(report[kind]);
  if (!section) return null;
  const methods = kind === 'retrieval'
    ? asRecord(section.modes)
    : Object.fromEntries(['rule_only', 'rule_plus_semantic'].map((key) => [key, section[key]]));
  if (!methods) return null;

  const rows: EvaluationMetricRow[] = [];
  const samples: Record<string, unknown>[] = [];
  for (const [name, value] of Object.entries(methods)) {
    const method = asRecord(value);
    if (!method) continue;
    const metrics = Object.fromEntries(Object.entries(method).filter(([, v]) =>
      typeof v === 'string' || typeof v === 'number' || typeof v === 'boolean'));
    rows.push({ name, metrics });
    for (const key of ['per_query', 'cases', 'excluded_queries', 'excluded_cases']) {
      if (Array.isArray(method[key])) {
        for (const sample of method[key]) {
          const item = asRecord(sample);
          if (item) samples.push({ ...item, mode: name, excluded: key.startsWith('excluded_') });
        }
      }
    }
  }
  const comparison = kind === 'retrieval' ? asRecord(section.cross_role_comparison) : null;
  if (comparison) {
    for (const [name, key] of [
      ['岗位过滤开启', 'filtered_leakage_rate'],
      ['岗位过滤关闭', 'unfiltered_leakage_rate'],
    ] as const) {
      if (typeof comparison[key] === 'number') {
        rows.push({ name, metrics: { cross_role_leakage_rate: comparison[key] } });
      }
    }
  }
  return {
    title: kind === 'retrieval' ? '检索方式与岗位感知对照实验' : '规则审核与语义审核对照实验',
    status: rows.length === 0 ? 'not_run' : rows.some((row) =>
      row.metrics.status === 'skipped' || row.metrics.status === 'incomplete') ? 'partial' : 'ok',
    source_file: asOptionalString(report.filename),
    generated_at: asOptionalString(report.generated_at),
    summary_notes: asOptionalString(section.reason),
    rows,
    samples,
  };
}

export async function fetchAdminEvaluations(signal?: AbortSignal): Promise<EvaluationsPayload> {
  const data = await apiRequest<unknown>('/api/v1/admin/evaluations', {
    method: 'GET',
    signal,
  });
  const record = asRecord(data) ?? {};
  const retrievalRaw =
    record.retrieval ?? record.retrieval_comparison ?? record.retrieval_evaluation;
  const reviewRaw = record.review ?? record.review_comparison ?? record.review_evaluation;

  let retrieval = normalizeEvaluationSection(retrievalRaw, '检索方式与岗位感知对照实验');
  let review = normalizeEvaluationSection(reviewRaw, '规则审核与语义审核对照实验');

  const extraSections: EvaluationSection[] = [];
  if (Array.isArray(record.experiments)) {
    const reports = record.experiments.flatMap((item) => {
      const report = asRecord(item);
      return report && (asRecord(report.retrieval)?.modes || asRecord(report.review)?.rule_only) ? [report] : [];
    });
    const latest = reports.sort((a, b) => {
      const timestamp = (report: Record<string, unknown>) =>
        Date.parse(String(report.generated_at ?? '')) || 0;
      return timestamp(b) - timestamp(a) || Number(b.filename === 'latest.json') - Number(a.filename === 'latest.json');
    })[0];
    if (latest) {
      retrieval = normalizeRunnerSection(latest, 'retrieval') ?? retrieval;
      review = normalizeRunnerSection(latest, 'review') ?? review;
    }
    for (const [idx, item] of record.experiments.entries()) {
      if (reports.some((report) => report === item)) continue;
      const normalized = normalizeEvaluationSection(item, `实验 ${idx + 1}`);
      if (normalized) extraSections.push(normalized);
    }
  }

  const topStatus = asString(record.status, 'ok');
  const hasAnyRows = Boolean(
    (retrieval && retrieval.status !== 'not_run' && (retrieval.rows.length > 0 || retrieval.samples.length > 0)) ||
      (review && review.status !== 'not_run' && (review.rows.length > 0 || review.samples.length > 0)) ||
      extraSections.some((sec) => sec.status !== 'not_run' && (sec.rows.length > 0 || sec.samples.length > 0)),
  );

  return {
    status: topStatus === 'not_run' || !hasAnyRows ? 'not_run' : topStatus,
    generated_at: asOptionalString(record.generated_at ?? record.updated_at),
    message: asOptionalString(record.message),
    retrieval,
    review,
    extraSections,
  };
}
