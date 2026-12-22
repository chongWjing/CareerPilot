export type TabId = 'overview' | 'knowledge' | 'questions' | 'case-reviews' | 'runs' | 'evaluations';

export type HealthState = 'loading' | 'healthy' | 'unavailable';

export type RetrievalMode = 'auto' | 'lexical' | 'hybrid';

export interface AdminUser {
  id?: string;
  email: string;
  account_role: string;
}

export interface LoginResponse {
  access_token?: string;
  token_type?: string;
  expires_at?: string;
  email?: string;
  account_role?: string;
  user?: AdminUser;
}

export interface SkillOption {
  id: string;
  name: string;
  weight?: number;
  target_mastery?: number;
}

export interface AdminRoleSummary {
  id: string;
  name: string;
  skill_count: number;
  document_count: number;
  active_document_count?: number;
  chunk_count?: number;
  question_count: number;
  approved_question_count?: number;
  draft_question_count?: number;
  pending_question_count?: number;
  pending_case_review_count?: number;
  skills?: SkillOption[];
}

export interface AdminDocument {
  id: number | string;
  role_id: string;
  role_name?: string;
  source_path: string;
  title: string;
  content_sha256: string;
  active: boolean;
  chunk_count: number;
  vectorized_count: number;
  created_at?: string | null;
}

export interface ImportBatch {
  id: string;
  role_id: string;
  source_name: string;
  source_type: string;
  status: string;
  doc_count: number;
  chunk_count: number;
  vectorized_count: number;
  error_detail: string | null;
  created_at: string;
  finished_at: string | null;
}

export interface KnowledgeHit {
  chunk_id: number;
  document_id?: number;
  source_path: string;
  content_sha256?: string;
  title: string;
  heading: string;
  start_line: number;
  text: string;
  score?: number;
}

export interface KnowledgeSearchMeta {
  mode?: string;
  active_branches?: number;
  results: KnowledgeHit[];
}

export interface QuestionOption {
  id: string;
  text: string;
}

export interface RubricItem {
  criterion: string;
  max_score: number;
  guidance: string;
}

export type QuestionType = 'mcq' | 'practical_case';
export type QuestionDifficulty = 'basic' | 'medium' | 'challenge';
export type ReviewStatus = 'draft' | 'approved' | 'rejected';

export interface AdminQuestion {
  id: string;
  role_id: string;
  skill_id: string;
  skill_name?: string;
  question_type: QuestionType | string;
  difficulty: QuestionDifficulty | string;
  prompt: string;
  options?: QuestionOption[] | null;
  correct_option_id?: string | null;
  rubric?: RubricItem[] | null;
  explanation: string;
  source_path?: string | null;
  error_tags?: Record<string, string> | string[] | null;
  review_status: ReviewStatus | string;
  created_at?: string | null;
}

export interface CreateQuestionPayload {
  role_id: string;
  skill_id: string;
  question_type: QuestionType;
  difficulty: QuestionDifficulty;
  prompt: string;
  options?: QuestionOption[] | null;
  correct_option_id?: string | null;
  rubric?: RubricItem[] | null;
  explanation: string;
  source_path?: string | null;
  error_tags?: Record<string, string> | null;
  review_status: 'draft' | 'approved';
}

export type RunStatus = 'queued' | 'running' | 'published' | 'failed' | 'interrupted' | 'rejected';

export interface AgentRunSummary {
  id: string;
  role_id: string;
  task_id: string;
  task_title?: string | null;
  user_id?: string;
  user_email?: string | null;
  retry_of_run_id?: string | null;
  status: RunStatus | string;
  stage: string;
  rework_count: number;
  result_summary?: Record<string, unknown> | null;
  error_message?: string | null;
  resource_id?: string | null;
  published?: boolean | null;
  manual_review_note?: string | null;
  created_at: string;
  updated_at: string;
}

export interface AgentEventItem {
  seq: number;
  kind: string;
  stage: string;
  data: Record<string, unknown>;
  created_at: string;
}

export interface ResourceCitationItem {
  id?: string;
  citation_index: number;
  chunk_id?: number | null;
  source_path: string;
  title: string;
  heading: string;
  start_line: number;
  snippet: string;
}

export interface LearningResourceDetail {
  id: string;
  title: string;
  lecture_markdown?: string;
  case_guide_markdown?: string;
  exercise_json?: Record<string, unknown> | null;
  review_report?: Record<string, unknown> | null;
  published: boolean;
  manual_review_note?: string | null;
  created_at?: string;
  citations?: ResourceCitationItem[];
}

export interface AgentRunDetail {
  run: AgentRunSummary;
  events: AgentEventItem[];
  resource: LearningResourceDetail | null;
  review_report: Record<string, unknown> | null;
  citations: ResourceCitationItem[];
}

export interface EvaluationMetricRow {
  name: string;
  metrics: Record<string, unknown>;
}

export interface EvaluationSection {
  status: string;
  title: string;
  generated_at?: string | null;
  source_file?: string | null;
  summary_notes?: string | null;
  rows: EvaluationMetricRow[];
  samples: Record<string, unknown>[];
}

export interface EvaluationsPayload {
  status: string;
  generated_at?: string | null;
  message?: string | null;
  retrieval: EvaluationSection | null;
  review: EvaluationSection | null;
  extraSections: EvaluationSection[];
}
