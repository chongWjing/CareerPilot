import { FormEvent, useCallback, useEffect, useMemo, useState } from 'react';
import {
  createAdminQuestion,
  fetchAdminQuestions,
  fetchRoleSkills,
  reviewAdminQuestion,
} from '../api';
import type {
  AdminQuestion,
  AdminRoleSummary,
  QuestionDifficulty,
  QuestionOption,
  QuestionType,
  RubricItem,
  SkillOption,
} from '../types';
import { formatDateTime, roleDisplayName, StatusBadge } from './StatusBadge';

interface QuestionsTabProps {
  roles: AdminRoleSummary[];
  initialRoleFilter?: string;
  onDataChanged?: () => void;
}

const DEFAULT_OPTIONS: Array<{ id: string; text: string; errorTag: string }> = [
  { id: 'A', text: '', errorTag: '' },
  { id: 'B', text: '', errorTag: '' },
  { id: 'C', text: '', errorTag: '' },
  { id: 'D', text: '', errorTag: '' },
];

const DEFAULT_RUBRIC: RubricItem[] = [
  { criterion: '核心目标与边界拆解', max_score: 5, guidance: '明确业务目标、适用范围与边界条件' },
  { criterion: '评估指标与阈值设计', max_score: 5, guidance: '指标可量化、阈值及采样窗口清晰' },
  { criterion: '风险识别与降级方案', max_score: 5, guidance: '覆盖失败场景、回滚条件与兜底策略' },
  { criterion: '落地节奏与可验证性', max_score: 5, guidance: '给出灰度验证路径与验收依据' },
];

export function QuestionsTab({
  roles,
  initialRoleFilter = '',
  onDataChanged,
}: QuestionsTabProps) {
  const [roleFilter, setRoleFilter] = useState(initialRoleFilter);
  const [typeFilter, setTypeFilter] = useState('');
  const [statusFilter, setStatusFilter] = useState('');

  const [questions, setQuestions] = useState<AdminQuestion[]>([]);
  const [loadState, setLoadState] = useState<'loading' | 'ready' | 'error'>('loading');
  const [loadError, setLoadError] = useState<string | null>(null);
  const [mutatingId, setMutatingId] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const [showCreate, setShowCreate] = useState(false);
  const [createRoleId, setCreateRoleId] = useState(initialRoleFilter || roles[0]?.id || '');
  const [skills, setSkills] = useState<SkillOption[]>([]);
  const [skillsLoading, setSkillsLoading] = useState(false);
  const [createSkillId, setCreateSkillId] = useState('');
  const [questionType, setQuestionType] = useState<QuestionType>('mcq');
  const [difficulty, setDifficulty] = useState<QuestionDifficulty>('medium');
  const [initialReviewStatus, setInitialReviewStatus] = useState<'draft' | 'approved'>('draft');
  const [prompt, setPrompt] = useState('');
  const [explanation, setExplanation] = useState('');
  const [sourcePath, setSourcePath] = useState('');
  const [options, setOptions] = useState(DEFAULT_OPTIONS);
  const [correctOptionId, setCorrectOptionId] = useState('A');
  const [rubric, setRubric] = useState<RubricItem[]>(DEFAULT_RUBRIC);
  const [creating, setCreating] = useState(false);
  const [createError, setCreateError] = useState<string | null>(null);
  const [createSuccess, setCreateSuccess] = useState<string | null>(null);

  const roleMap = useMemo(() => new Map(roles.map((r) => [r.id, r.name])), [roles]);

  useEffect(() => {
    if (initialRoleFilter) {
      setRoleFilter(initialRoleFilter);
      setCreateRoleId(initialRoleFilter);
    }
  }, [initialRoleFilter]);

  useEffect(() => {
    if (!createRoleId && roles.length > 0) {
      setCreateRoleId(roles[0].id);
    }
  }, [roles, createRoleId]);

  useEffect(() => {
    if (!createRoleId) {
      setSkills([]);
      setCreateSkillId('');
      return;
    }
    const matchingRole = roles.find((r) => r.id === createRoleId);
    if (matchingRole?.skills && matchingRole.skills.length > 0) {
      setSkills(matchingRole.skills);
      setCreateSkillId((prev) =>
        prev && matchingRole.skills?.some((s) => s.id === prev)
          ? prev
          : matchingRole.skills?.[0]?.id ?? '',
      );
      return;
    }

    const controller = new AbortController();
    setSkillsLoading(true);
    void fetchRoleSkills(createRoleId, controller.signal)
      .then((items) => {
        if (controller.signal.aborted) return;
        setSkills(items);
        setCreateSkillId((prev) =>
          prev && items.some((s) => s.id === prev) ? prev : items[0]?.id ?? '',
        );
      })
      .catch(() => {
        if (!controller.signal.aborted) {
          setSkills([]);
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) setSkillsLoading(false);
      });
    return () => controller.abort();
  }, [createRoleId, roles]);

  const loadQuestions = useCallback(
    async (signal?: AbortSignal) => {
      setLoadState('loading');
      setLoadError(null);
      try {
        const items = await fetchAdminQuestions(
          {
            roleId: roleFilter || undefined,
            questionType: typeFilter || undefined,
            reviewStatus: statusFilter || undefined,
          },
          signal,
        );
        if (signal?.aborted) return;
        setQuestions(items);
        setLoadState('ready');
      } catch (err) {
        if (signal?.aborted) return;
        setLoadError(err instanceof Error ? err.message : '题库列表加载失败');
        setLoadState('error');
      }
    },
    [roleFilter, typeFilter, statusFilter],
  );

  useEffect(() => {
    const controller = new AbortController();
    void loadQuestions(controller.signal);
    return () => controller.abort();
  }, [loadQuestions]);

  async function handleReview(questionId: string, nextStatus: 'approved' | 'rejected' | 'draft') {
    setMutatingId(questionId);
    setActionError(null);
    try {
      const updated = await reviewAdminQuestion(questionId, nextStatus);
      setQuestions((prev) =>
        prev.map((q) =>
          q.id === questionId
            ? { ...q, review_status: updated.review_status || nextStatus }
            : q,
        ),
      );
      onDataChanged?.();
    } catch (err) {
      setActionError(err instanceof Error ? err.message : '更新题目审核状态失败');
    } finally {
      setMutatingId(null);
    }
  }

  function resetCreateForm() {
    setPrompt('');
    setExplanation('');
    setSourcePath('');
    setOptions(DEFAULT_OPTIONS.map((item) => ({ ...item })));
    setCorrectOptionId('A');
    setRubric(DEFAULT_RUBRIC.map((item) => ({ ...item })));
  }

  async function handleCreateSubmit(event: FormEvent) {
    event.preventDefault();
    setCreateError(null);
    setCreateSuccess(null);

    if (!createRoleId || !createSkillId.trim()) {
      setCreateError('请选择岗位与关联能力项');
      return;
    }
    if (!prompt.trim()) {
      setCreateError('请填写题干或实战场景描述');
      return;
    }
    if (!explanation.trim()) {
      setCreateError('请填写解析或参考评分要点');
      return;
    }

    if (questionType === 'mcq') {
      const cleanedOptions: QuestionOption[] = options
        .map((opt) => ({ id: opt.id.trim(), text: opt.text.trim() }))
        .filter((opt) => opt.id && opt.text);
      if (cleanedOptions.length < 2) {
        setCreateError('单选题至少需要 2 个有效选项');
        return;
      }
      if (!cleanedOptions.some((opt) => opt.id === correctOptionId)) {
        setCreateError('请确保正确选项在已填写的有效选项中');
        return;
      }

      const errorTags: Record<string, string> = {};
      for (const opt of options) {
        if (opt.id !== correctOptionId && opt.text.trim() && opt.errorTag.trim()) {
          errorTags[opt.id] = opt.errorTag.trim();
        }
      }

      setCreating(true);
      try {
        await createAdminQuestion({
          role_id: createRoleId,
          skill_id: createSkillId.trim(),
          question_type: 'mcq',
          difficulty,
          prompt: prompt.trim(),
          options: cleanedOptions,
          correct_option_id: correctOptionId,
          rubric: null,
          explanation: explanation.trim(),
          source_path: sourcePath.trim() || null,
          error_tags: Object.keys(errorTags).length > 0 ? errorTags : null,
          review_status: initialReviewStatus,
        });
        setCreateSuccess('新单选题已写入题库');
        resetCreateForm();
        void loadQuestions();
        onDataChanged?.();
      } catch (err) {
        setCreateError(err instanceof Error ? err.message : '创建单选题失败');
      } finally {
        setCreating(false);
      }
      return;
    }

    const cleanedRubric = rubric
      .map((item) => ({
        criterion: item.criterion.trim(),
        max_score: Number(item.max_score),
        guidance: item.guidance.trim(),
      }))
      .filter((item) => item.criterion && item.max_score > 0);
    if (cleanedRubric.length === 0) {
      setCreateError('实战案例至少需要 1 条有效的评分准则');
      return;
    }

    setCreating(true);
    try {
      await createAdminQuestion({
        role_id: createRoleId,
        skill_id: createSkillId.trim(),
        question_type: 'practical_case',
        difficulty,
        prompt: prompt.trim(),
        options: null,
        correct_option_id: null,
        rubric: cleanedRubric,
        explanation: explanation.trim(),
        source_path: sourcePath.trim() || null,
        error_tags: null,
        review_status: initialReviewStatus,
      });
      setCreateSuccess('新岗位实战案例已写入题库');
      resetCreateForm();
      void loadQuestions();
      onDataChanged?.();
    } catch (err) {
      setCreateError(err instanceof Error ? err.message : '创建实战案例失败');
    } finally {
      setCreating(false);
    }
  }

  const rubricTotal = rubric.reduce((sum, item) => sum + (Number(item.max_score) || 0), 0);

  return (
    <div className="tab-stack">
      <div className="page-head">
        <div>
          <h1>题库与实战案例</h1>
          <p className="muted-copy">
            按岗位、题型与审核状态筛选单选题及 20 分制岗位实战案例，支持新建录入与审核通过/驳回。
          </p>
        </div>

        <button
          type="button"
          className="btn btn-primary"
          aria-expanded={showCreate}
          onClick={() => {
            setShowCreate((prev) => !prev);
            setCreateError(null);
            setCreateSuccess(null);
          }}
        >
          {showCreate ? '收起新建表单' : '+ 新建题目 / 实战案例'}
        </button>
      </div>

      {showCreate && (
        <section className="panel" aria-labelledby="create-question-heading">
          <div className="panel-header">
            <div>
              <h2 id="create-question-heading">新建题目或实战案例</h2>
              <p className="muted-copy small">
                提交至 <code>POST /api/v1/admin/questions</code>，实战案例建议使用总分 20 分的 Rubric
                评分规范。
              </p>
            </div>
          </div>

          {createError && (
            <div className="alert alert-danger" role="alert">
              {createError}
            </div>
          )}
          {createSuccess && (
            <div className="alert alert-success" role="status">
              {createSuccess}
            </div>
          )}

          <form className="stack-form" onSubmit={handleCreateSubmit}>
            <div className="form-grid-3">
              <label className="field">
                <span>所属岗位</span>
                <select
                  value={createRoleId}
                  onChange={(e) => setCreateRoleId(e.target.value)}
                  disabled={creating || roles.length === 0}
                  required
                >
                  {roles.length === 0 && <option value="">暂无岗位</option>}
                  {roles.map((r) => (
                    <option key={r.id} value={r.id}>
                      {r.name}
                    </option>
                  ))}
                </select>
              </label>

              <label className="field">
                <span>能力项</span>
                {skills.length > 0 ? (
                  <select
                    value={createSkillId}
                    onChange={(e) => setCreateSkillId(e.target.value)}
                    disabled={creating || skillsLoading}
                    required
                  >
                    {skills.map((s) => (
                      <option key={s.id} value={s.id}>
                        {s.name} ({s.id})
                      </option>
                    ))}
                  </select>
                ) : (
                  <input
                    type="text"
                    value={createSkillId}
                    onChange={(e) => setCreateSkillId(e.target.value)}
                    placeholder={skillsLoading ? '正在加载能力项…' : '输入 skill_id'}
                    disabled={creating}
                    required
                  />
                )}
              </label>

              <label className="field">
                <span>题型</span>
                <select
                  value={questionType}
                  onChange={(e) => setQuestionType(e.target.value as QuestionType)}
                  disabled={creating}
                >
                  <option value="mcq">单选题 (mcq)</option>
                  <option value="practical_case">岗位实战案例 (practical_case)</option>
                </select>
              </label>
            </div>

            <div className="form-grid-3">
              <label className="field">
                <span>难度</span>
                <select
                  value={difficulty}
                  onChange={(e) => setDifficulty(e.target.value as QuestionDifficulty)}
                  disabled={creating}
                >
                  <option value="basic">基础 (basic)</option>
                  <option value="medium">进阶 (medium)</option>
                  <option value="challenge">挑战 (challenge)</option>
                </select>
              </label>

              <label className="field">
                <span>初始审核状态</span>
                <select
                  value={initialReviewStatus}
                  onChange={(e) =>
                    setInitialReviewStatus(e.target.value as 'draft' | 'approved')
                  }
                  disabled={creating}
                >
                  <option value="draft">待审核 (draft)</option>
                  <option value="approved">直接通过 (approved)</option>
                </select>
              </label>

              <label className="field">
                <span>出处路径（可选）</span>
                <input
                  type="text"
                  value={sourcePath}
                  onChange={(e) => setSourcePath(e.target.value)}
                  placeholder="knowledge/ai-product-manager/launch-metrics.md"
                  disabled={creating}
                />
              </label>
            </div>

            <label className="field">
              <span>{questionType === 'mcq' ? '题干' : '实战任务场景与要求'}</span>
              <textarea
                rows={3}
                value={prompt}
                onChange={(e) => setPrompt(e.target.value)}
                placeholder={
                  questionType === 'mcq'
                    ? '输入清晰、无歧义的单选题干'
                    : '描述业务背景、输入约束与交付物要求'
                }
                disabled={creating}
                required
              />
            </label>

            {questionType === 'mcq' ? (
              <div className="subcard">
                <div className="row-between">
                  <h3>选项与错因标签</h3>
                  {options.length < 6 && (
                    <button
                      type="button"
                      className="btn btn-ghost btn-sm"
                      onClick={() =>
                        setOptions((prev) => [
                          ...prev,
                          {
                            id: String.fromCharCode(65 + prev.length),
                            text: '',
                            errorTag: '',
                          },
                        ])
                      }
                    >
                      + 添加选项
                    </button>
                  )}
                </div>
                <div className="options-builder">
                  {options.map((opt, idx) => (
                    <div key={opt.id} className="option-row">
                      <label className="radio-pill">
                        <input
                          type="radio"
                          name="correct-option"
                          checked={correctOptionId === opt.id}
                          onChange={() => setCorrectOptionId(opt.id)}
                          disabled={creating}
                        />
                        <span>
                          {opt.id} {correctOptionId === opt.id ? '（正确）' : ''}
                        </span>
                      </label>
                      <input
                        type="text"
                        value={opt.text}
                        placeholder={`选项 ${opt.id} 内容`}
                        onChange={(e) =>
                          setOptions((prev) =>
                            prev.map((item, i) =>
                              i === idx ? { ...item, text: e.target.value } : item,
                            ),
                          )
                        }
                        disabled={creating}
                        required={idx < 2}
                      />
                      <input
                        type="text"
                        value={opt.errorTag}
                        placeholder={
                          correctOptionId === opt.id ? '正确选项无需错因' : '错因标签（可选）'
                        }
                        onChange={(e) =>
                          setOptions((prev) =>
                            prev.map((item, i) =>
                              i === idx ? { ...item, errorTag: e.target.value } : item,
                            ),
                          )
                        }
                        disabled={creating || correctOptionId === opt.id}
                      />
                      {options.length > 2 && (
                        <button
                          type="button"
                          className="btn btn-ghost btn-sm"
                          onClick={() => {
                            const remaining = options.filter((_, i) => i !== idx);
                            setOptions(remaining);
                            if (correctOptionId === opt.id && remaining[0]) {
                              setCorrectOptionId(remaining[0].id);
                            }
                          }}
                          disabled={creating}
                        >
                          删除
                        </button>
                      )}
                    </div>
                  ))}
                </div>
              </div>
            ) : (
              <div className="subcard">
                <div className="row-between">
                  <div>
                    <h3>20 分制 Rubric 评分准则</h3>
                    <span className={rubricTotal === 20 ? 'text-success small' : 'text-warning small'}>
                      当前合计：{rubricTotal} 分{rubricTotal !== 20 ? '（建议调整为 20 分）' : '（符合 20 分标准）'}
                    </span>
                  </div>
                  <button
                    type="button"
                    className="btn btn-ghost btn-sm"
                    onClick={() =>
                      setRubric((prev) => [
                        ...prev,
                        { criterion: '', max_score: 5, guidance: '' },
                      ])
                    }
                    disabled={creating}
                  >
                    + 新增评分项
                  </button>
                </div>

                <div className="rubric-builder">
                  {rubric.map((item, idx) => (
                    <div key={idx} className="rubric-row">
                      <input
                        type="text"
                        value={item.criterion}
                        placeholder="评分维度名称"
                        onChange={(e) =>
                          setRubric((prev) =>
                            prev.map((r, i) =>
                              i === idx ? { ...r, criterion: e.target.value } : r,
                            ),
                          )
                        }
                        disabled={creating}
                        required
                      />
                      <input
                        type="number"
                        min={1}
                        max={20}
                        value={item.max_score}
                        onChange={(e) =>
                          setRubric((prev) =>
                            prev.map((r, i) =>
                              i === idx ? { ...r, max_score: Number(e.target.value) } : r,
                            ),
                          )
                        }
                        disabled={creating}
                        required
                      />
                      <input
                        type="text"
                        value={item.guidance}
                        placeholder="得分指导与扣分边界"
                        onChange={(e) =>
                          setRubric((prev) =>
                            prev.map((r, i) =>
                              i === idx ? { ...r, guidance: e.target.value } : r,
                            ),
                          )
                        }
                        disabled={creating}
                      />
                      {rubric.length > 1 && (
                        <button
                          type="button"
                          className="btn btn-ghost btn-sm"
                          onClick={() =>
                            setRubric((prev) => prev.filter((_, i) => i !== idx))
                          }
                          disabled={creating}
                        >
                          移除
                        </button>
                      )}
                    </div>
                  ))}
                </div>
              </div>
            )}

            <label className="field">
              <span>{questionType === 'mcq' ? '答案解析' : '参考方案与评分说明'}</span>
              <textarea
                rows={3}
                value={explanation}
                onChange={(e) => setExplanation(e.target.value)}
                placeholder="解释为何选该答案，或实战案例的核心得分逻辑"
                disabled={creating}
                required
              />
            </label>

            <div className="action-row end">
              <button
                type="button"
                className="btn btn-secondary"
                onClick={() => setShowCreate(false)}
                disabled={creating}
              >
                取消
              </button>
              <button type="submit" className="btn btn-primary" disabled={creating}>
                {creating ? '提交中…' : '保存题目'}
              </button>
            </div>
          </form>
        </section>
      )}

      <section className="panel" aria-labelledby="questions-bank-heading">
        <div className="panel-header wrap">
          <div>
            <h2 id="questions-bank-heading">题目与实战案例库</h2>
            <p className="muted-copy small">
              当前共 {questions.length} 条记录 · 只有状态为 <code>approved</code> 的题目与案例才向学员端开放
            </p>
          </div>

          <div className="filter-bar">
            <label className="field field-inline">
              <span>岗位</span>
              <select value={roleFilter} onChange={(e) => setRoleFilter(e.target.value)}>
                <option value="">全部岗位</option>
                {roles.map((r) => (
                  <option key={r.id} value={r.id}>
                    {r.name}
                  </option>
                ))}
              </select>
            </label>

            <label className="field field-inline">
              <span>题型</span>
              <select value={typeFilter} onChange={(e) => setTypeFilter(e.target.value)}>
                <option value="">全部题型</option>
                <option value="mcq">单选题 (mcq)</option>
                <option value="practical_case">实战案例 (practical_case)</option>
              </select>
            </label>

            <label className="field field-inline">
              <span>审核状态</span>
              <select value={statusFilter} onChange={(e) => setStatusFilter(e.target.value)}>
                <option value="">全部状态</option>
                <option value="draft">待审核 (draft)</option>
                <option value="approved">已通过 (approved)</option>
                <option value="rejected">已驳回 (rejected)</option>
              </select>
            </label>

            <button
              type="button"
              className="btn btn-secondary"
              onClick={() => void loadQuestions()}
              disabled={loadState === 'loading'}
            >
              刷新
            </button>
          </div>
        </div>

        {actionError && (
          <div className="alert alert-danger" role="alert">
            {actionError}
          </div>
        )}

        {loadState === 'loading' && (
          <div className="state-box" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>正在加载题库…</span>
          </div>
        )}

        {loadState === 'error' && (
          <div className="alert alert-danger row-between" role="alert">
            <span>{loadError ?? '题库加载失败'}</span>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={() => void loadQuestions()}
            >
              重试
            </button>
          </div>
        )}

        {loadState === 'ready' && questions.length === 0 && (
          <div className="state-box state-box-illustrated" role="status">
            <img src="/assets/empty-state.png" alt="" aria-hidden="true" className="empty-state-art" />
            <span>当前筛选条件下暂无题目或实战案例。</span>
          </div>
        )}

        {loadState === 'ready' && questions.length > 0 && (
          <ul className="question-list">
            {questions.map((q) => {
              const isBusy = mutatingId === q.id;
              const totalPoints = (q.rubric ?? []).reduce(
                (sum, r) => sum + (Number(r.max_score) || 0),
                0,
              );
              return (
                <li key={q.id} className="question-card">
                  <div className="question-top">
                    <div className="badge-row">
                      <StatusBadge status={q.question_type} />
                      <StatusBadge status={q.difficulty} />
                      <StatusBadge status={q.review_status} />
                      <span className="pill-meta">
                        {roleDisplayName(q.role_id, roleMap)} · {q.skill_name || q.skill_id}
                      </span>
                    </div>
                    <div className="action-row">
                      <button
                        type="button"
                        className="btn btn-success btn-sm"
                        disabled={isBusy || q.review_status === 'approved'}
                        onClick={() => void handleReview(q.id, 'approved')}
                      >
                        {isBusy ? '处理中…' : '通过'}
                      </button>
                      <button
                        type="button"
                        className="btn btn-danger btn-sm"
                        disabled={isBusy || q.review_status === 'rejected'}
                        onClick={() => void handleReview(q.id, 'rejected')}
                      >
                        驳回
                      </button>
                      {q.review_status !== 'draft' && (
                        <button
                          type="button"
                          className="btn btn-ghost btn-sm"
                          disabled={isBusy}
                          onClick={() => void handleReview(q.id, 'draft')}
                        >
                          设为待审
                        </button>
                      )}
                    </div>
                  </div>

                  <p className="question-prompt">{q.prompt}</p>

                  {q.question_type === 'mcq' && q.options && q.options.length > 0 && (
                    <ul className="mcq-options">
                      {q.options.map((opt) => {
                        const isCorrect = opt.id === q.correct_option_id;
                        const tag =
                          q.error_tags && !Array.isArray(q.error_tags)
                            ? q.error_tags[opt.id]
                            : undefined;
                        return (
                          <li key={opt.id} className={isCorrect ? 'is-correct' : undefined}>
                            <span className="opt-id">{opt.id}.</span>
                            <span>{opt.text}</span>
                            {isCorrect && <span className="pill-correct">标准答案</span>}
                            {tag && <span className="pill-meta">错因：{tag}</span>}
                          </li>
                        );
                      })}
                    </ul>
                  )}

                  {q.question_type === 'practical_case' && q.rubric && q.rubric.length > 0 && (
                    <div className="rubric-preview">
                      <div className="rubric-preview-head">
                        <span>Rubric 评分规范</span>
                        <span className="pill-meta">满分 {totalPoints} 分</span>
                      </div>
                      <table className="data-table compact">
                        <thead>
                          <tr>
                            <th>评分维度</th>
                            <th>分值</th>
                            <th>评分标准</th>
                          </tr>
                        </thead>
                        <tbody>
                          {q.rubric.map((item, idx) => (
                            <tr key={idx}>
                              <td>{item.criterion}</td>
                              <td>
                                <strong>{item.max_score}</strong>
                              </td>
                              <td>{item.guidance || '—'}</td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}

                  <details className="question-details">
                    <summary>查看解析与出处信息</summary>
                    <p className="explanation-body">{q.explanation}</p>
                    <div className="question-meta-foot">
                      <span>题目 ID：<code>{q.id}</code></span>
                      {q.source_path && <span>出处：<code>{q.source_path}</code></span>}
                      {q.created_at && <span>创建于 {formatDateTime(q.created_at)}</span>}
                    </div>
                  </details>
                </li>
              );
            })}
          </ul>
        )}
      </section>
    </div>
  );
}
