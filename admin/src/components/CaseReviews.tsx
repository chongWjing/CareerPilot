import { useEffect, useMemo, useRef, useState } from 'react';
import { fetchCaseSubmissions, submitCaseReview } from '../api';
import type { CaseSubmission } from '../api';
import type { AdminRoleSummary } from '../types';
import { RefreshIcon } from './Icons';
import { formatDateTime, roleDisplayName, StatusBadge } from './StatusBadge';

export interface CaseReviewCriterionDraft {
  score: string;
  feedback: string;
}

export interface CaseReviewDraft {
  scores: CaseReviewCriterionDraft[];
  note: string;
}

export function hasReviewDraftContent(draft?: CaseReviewDraft): boolean {
  if (!draft) return false;
  return (
    draft.note.trim().length > 0 ||
    draft.scores.some((row) => row.score.trim().length > 0 || row.feedback.trim().length > 0)
  );
}

function normalizeDraftScores(
  criteriaCount: number,
  draft?: CaseReviewDraft,
): CaseReviewCriterionDraft[] {
  return Array.from({ length: criteriaCount }, (_, idx) => ({
    score: draft?.scores[idx]?.score ?? '',
    feedback: draft?.scores[idx]?.feedback ?? '',
  }));
}

function parseCriterionScore(
  raw: string,
  maxScore: number,
): { valid: boolean; value: number | null; outOfRange: boolean } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { valid: false, value: null, outOfRange: false };
  }
  if (/^[0-9]+$/.test(trimmed)) {
    const value = Number(trimmed);
    if (value <= maxScore) {
      return { valid: true, value, outOfRange: false };
    }
  }
  return { valid: false, value: null, outOfRange: true };
}

interface CaseReviewsProps {
  roles: AdminRoleSummary[];
  initialRoleFilter?: string;
  drafts: Record<string, CaseReviewDraft>;
  onUpdateDraft: (submissionId: string, draft: CaseReviewDraft) => void;
  onClearDraft: (submissionId: string) => void;
  onDataChanged?: () => void;
}

export function CaseReviews({
  roles,
  initialRoleFilter = '',
  drafts,
  onUpdateDraft,
  onClearDraft,
  onDataChanged,
}: CaseReviewsProps) {
  const [status, setStatus] = useState<'pending' | 'reviewed'>('pending');
  const [roleFilter, setRoleFilter] = useState(initialRoleFilter);
  const [offset, setOffset] = useState(0);
  const [revision, setRevision] = useState(0);
  const [page, setPage] = useState<{ items: CaseSubmission[]; has_more: boolean } | null>(null);
  const [error, setError] = useState('');
  const [saved, setSaved] = useState(false);
  const [selected, setSelected] = useState<CaseSubmission | null>(null);

  const roleMap = useMemo(() => new Map(roles.map((r) => [r.id, r.name])), [roles]);

  useEffect(() => {
    setRoleFilter(initialRoleFilter);
    setOffset(0);
    setSelected(null);
    setSaved(false);
  }, [initialRoleFilter]);

  useEffect(() => {
    const controller = new AbortController();
    setPage(null);
    setError('');
    void fetchCaseSubmissions(status, offset, controller.signal, roleFilter).then(
      (next) => {
        if (controller.signal.aborted) return;
        if (!next.items.length && offset > 0) setOffset(Math.max(0, offset - 20));
        setPage(next);
      },
      (failure: unknown) => {
        if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : '读取失败');
      },
    );
    return () => controller.abort();
  }, [status, roleFilter, offset, revision]);

  function switchStatus(nextStatus: 'pending' | 'reviewed') {
    if (nextStatus === status) return;
    setStatus(nextStatus);
    setOffset(0);
    setSelected(null);
    setSaved(false);
  }

  function handleRoleChange(nextRole: string) {
    setRoleFilter(nextRole);
    setOffset(0);
    setSelected(null);
    setSaved(false);
  }

  return (
    <section className="panel" aria-labelledby="case-reviews-title">
      <div className="panel-header wrap case-list-header">
        <div className="case-list-heading-group">
          <h2 id="case-reviews-title" className="mobile-only-title">实战作答复核</h2>
          <p className="muted-copy small">
            筛选并打开作答进行 Rubric 逐项评分，完成后同步正式成绩。
          </p>
        </div>

        <div className="case-toolbar">
          <div className="segmented-control" role="group" aria-label="复核状态筛选">
            <button
              type="button"
              className={`segmented-btn ${status === 'pending' ? 'is-active' : ''}`}
              aria-pressed={status === 'pending'}
              onClick={() => switchStatus('pending')}
            >
              待复核
            </button>
            <button
              type="button"
              className={`segmented-btn ${status === 'reviewed' ? 'is-active' : ''}`}
              aria-pressed={status === 'reviewed'}
              onClick={() => switchStatus('reviewed')}
            >
              已复核
            </button>
          </div>

          <label className="field-inline" aria-label="按岗位筛选作答">
            <span>岗位</span>
            <select
              value={roleFilter}
              onChange={(event) => handleRoleChange(event.target.value)}
            >
              <option value="">全部岗位</option>
              {roles.map((role) => {
                const pendingCount = role.pending_case_review_count ?? 0;
                return (
                  <option key={role.id} value={role.id}>
                    {role.name}
                    {status === 'pending' && pendingCount > 0 ? `（待复核 ${pendingCount}）` : ''}
                  </option>
                );
              })}
            </select>
          </label>

          <button
            type="button"
            className="btn btn-secondary btn-sm"
            onClick={() => setRevision((n) => n + 1)}
          >
            <RefreshIcon className="btn-icon-xs" />
            <span>刷新</span>
          </button>
        </div>
      </div>

      {saved && (
        <div className="alert alert-success row-between" role="status">
          <span>复核已保存，正式成绩与反馈已同步给学员。</span>
          <button type="button" className="btn btn-ghost btn-sm" onClick={() => setSaved(false)}>
            关闭提示
          </button>
        </div>
      )}

      {error && (
        <div className="alert alert-danger row-between" role="alert">
          <span>{error}</span>
          <button
            type="button"
            className="btn btn-secondary btn-sm"
            onClick={() => setRevision((n) => n + 1)}
          >
            重试
          </button>
        </div>
      )}

      {!page && !error && (
        <div className="state-box" role="status">
          <span className="spinner" aria-hidden="true" />
          <span>正在读取作答记录…</span>
        </div>
      )}

      {page && page.items.length === 0 && (
        <div className="state-box state-box-illustrated" role="status">
          <img src="/assets/empty-state.png" alt="" aria-hidden="true" className="empty-state-art" />
          <span>暂无{status === 'pending' ? '待复核' : '已复核'}的作答。</span>
        </div>
      )}

      {page && page.items.length > 0 && (
        <ul className="case-submission-list">
          {page.items.map((item) => {
            const isSelected = selected?.id === item.id;
            const isPendingMode = item.result.grading_mode !== 'human_reviewed';
            const isRulePending = item.result.grading_mode === 'rule_pending_review';
            const hasDraft = isPendingMode && hasReviewDraftContent(drafts[item.id]);
            return (
              <li
                key={item.id}
                className={`case-submission-card ${isSelected ? 'is-selected' : ''}`}
              >
                <div className="case-submission-main">
                  <div className="case-submission-head">
                    <div className="badge-row">
                      <strong className="case-submission-title">
                        {item.skill_name ?? roleDisplayName(item.role_id, roleMap)}
                      </strong>
                      <span className="pill-meta">{roleDisplayName(item.role_id, roleMap)}</span>
                      <StatusBadge
                        status={isPendingMode ? item.result.grading_mode : 'human_reviewed'}
                      />
                      {hasDraft && <span className="draft-indicator">有未提交草稿</span>}
                    </div>
                    <span className="muted-copy small">
                      提交于 {formatDateTime(item.submitted_at)}
                    </span>
                  </div>

                  <p className="case-submission-prompt">{item.prompt}</p>

                  <div className="case-submission-foot">
                    <div className="case-score-summary">
                      <span className="case-score-label">
                        {isPendingMode ? (isRulePending ? '规则初评' : 'AI 初评') : '人工成绩'}
                      </span>
                      <strong className="case-score-value">
                        {item.result.total_score} / {item.result.max_score}
                      </strong>
                    </div>

                    <button
                      className={`btn btn-sm ${isSelected ? 'btn-primary' : 'btn-secondary'}`}
                      type="button"
                      onClick={() => {
                        setSelected(item);
                        setSaved(false);
                      }}
                    >
                      {status === 'pending' ? '查看并评分' : '查看结果'}
                    </button>
                  </div>
                </div>
              </li>
            );
          })}
        </ul>
      )}

      {page && (page.has_more || offset > 0) && (
        <div className="pagination-bar row-between">
          <span className="muted-copy small">
            第 {Math.floor(offset / 20) + 1} 页 · 本页 {page.items.length} 条记录
          </span>
          <div className="action-row">
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              disabled={!offset}
              onClick={() => {
                setSelected(null);
                setOffset(offset - 20);
              }}
            >
              上一页
            </button>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              disabled={!page.has_more}
              onClick={() => {
                setSelected(null);
                setOffset(offset + 20);
              }}
            >
              下一页
            </button>
          </div>
        </div>
      )}

      {selected && (
        <ReviewDetail
          key={selected.id}
          item={selected}
          roleName={roleDisplayName(selected.role_id, roleMap)}
          draft={drafts[selected.id]}
          onUpdateDraft={onUpdateDraft}
          onClearDraft={onClearDraft}
          close={() => setSelected(null)}
          saved={() => {
            onClearDraft(selected.id);
            setSelected(null);
            setSaved(true);
            setRevision((n) => n + 1);
            onDataChanged?.();
          }}
        />
      )}
    </section>
  );
}

function ReviewDetail({
  item,
  roleName,
  draft,
  onUpdateDraft,
  onClearDraft,
  close,
  saved,
}: {
  item: CaseSubmission;
  roleName: string;
  draft?: CaseReviewDraft;
  onUpdateDraft: (submissionId: string, draft: CaseReviewDraft) => void;
  onClearDraft: (submissionId: string) => void;
  close: () => void;
  saved: () => void;
}) {
  const workbenchRef = useRef<HTMLFormElement | null>(null);
  const firstScoreRef = useRef<HTMLInputElement | null>(null);
  const criteria = item.result.rubric_breakdown;
  const scores = normalizeDraftScores(criteria.length, draft);
  const note = draft?.note ?? '';
  const hasDraft = hasReviewDraftContent(draft);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const pending = item.result.grading_mode !== 'human_reviewed';
  const initialMode = pending ? item.result.grading_mode : item.result.initial_assessment?.grading_mode;
  const initialLabel =
    initialMode === 'rule_pending_review'
      ? '规则初评参考'
      : initialMode && initialMode !== 'human_reviewed'
        ? 'AI 初评参考'
        : '初评参考';
  const initialScore = pending ? item.result.total_score : item.result.initial_assessment?.total_score;

  useEffect(() => {
    const prefersReducedMotion =
      typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const rafId = window.requestAnimationFrame(() => {
      const target = workbenchRef.current;
      if (!target) return;
      let stickyHeight = 0;
      const sidebar = document.querySelector<HTMLElement>('.sidebar');
      if (sidebar) {
        const sidebarStyle = window.getComputedStyle(sidebar);
        const sidebarRect = sidebar.getBoundingClientRect();
        if (sidebarStyle.position === 'sticky' && sidebarRect.width >= window.innerWidth - 4) {
          stickyHeight += sidebarRect.height;
        }
      }
      const contextBar = document.querySelector<HTMLElement>('.context-bar');
      if (contextBar) {
        const barStyle = window.getComputedStyle(contextBar);
        if (barStyle.display !== 'none' && barStyle.position === 'sticky') {
          stickyHeight += contextBar.getBoundingClientRect().height;
        }
      }
      const offset = Math.ceil(stickyHeight) + 16;
      target.style.scrollMarginTop = `${offset}px`;
      const top = Math.max(0, target.getBoundingClientRect().top + window.scrollY - offset);
      window.scrollTo({
        top,
        behavior: prefersReducedMotion ? 'auto' : 'smooth',
      });
      if (pending) {
        firstScoreRef.current?.focus({ preventScroll: true });
      } else {
        target.focus({ preventScroll: true });
      }
    });
    return () => window.cancelAnimationFrame(rafId);
  }, [item.id, pending]);

  const parsedScores = criteria.map((criterion, idx) =>
    parseCriterionScore(scores[idx]?.score ?? '', criterion.max_score),
  );
  const invalidScoreCount = parsedScores.filter((parsed) => parsed.outOfRange).length;
  const valid =
    criteria.length > 0 &&
    parsedScores.every((parsed, idx) => parsed.valid && (scores[idx]?.feedback ?? '').trim().length > 0);

  const liveTotal = parsedScores.reduce(
    (sum, parsed) => sum + (parsed.valid && parsed.value !== null ? parsed.value : 0),
    0,
  );
  const completedCount = parsedScores.filter(
    (parsed, idx) => parsed.valid && (scores[idx]?.feedback ?? '').trim().length > 0,
  ).length;
  const previewMax = item.result.max_score || criteria.reduce((sum, c) => sum + c.max_score, 0);
  const previewScore = pending ? liveTotal : item.result.total_score;
  const previewPct =
    previewMax > 0 ? Math.min(100, Math.max(0, Math.round((previewScore / previewMax) * 100))) : 0;

  return (
    <form
      ref={workbenchRef}
      tabIndex={-1}
      className="case-workbench"
      onSubmit={async (event) => {
        event.preventDefault();
        if (busy || !pending || !valid) return;
        setBusy(true);
        setError('');
        try {
          await submitCaseReview(
            item.id,
            parsedScores.map((parsed, idx) => ({
              score: parsed.value ?? 0,
              feedback: (scores[idx]?.feedback ?? '').trim(),
            })),
            note.trim(),
          );
          onClearDraft(item.id);
          saved();
        } catch (failure) {
          setError(failure instanceof Error ? failure.message : '复核保存失败');
        } finally {
          setBusy(false);
        }
      }}
    >
      <div className="case-workbench-head">
        <div>
          <div className="badge-row">
            <span className="pill-meta">{roleName}</span>
            <StatusBadge
              status={pending ? item.result.grading_mode : 'human_reviewed'}
              labelOverride={pending ? '待人工复核' : '已人工复核'}
            />
          </div>
          <h3>
            {item.skill_name ?? item.role_id} · 作答与评分
          </h3>
          <p className="muted-copy small">
            提交于 {formatDateTime(item.submitted_at)} · ID：
            <code className="code-inline">{item.id}</code>
          </p>
        </div>

        <div className="action-row">
          {pending && hasDraft && (
            <button
              type="button"
              className="btn btn-ghost btn-sm"
              disabled={busy}
              onClick={() => onClearDraft(item.id)}
            >
              放弃草稿
            </button>
          )}
          <button type="button" className="btn btn-secondary btn-sm" disabled={busy} onClick={close}>
            关闭
          </button>
        </div>
      </div>

      <div className="case-score-banner">
        <div className="case-score-banner-stats">
          <div>
            <span className="field-label">
              {pending ? '人工实时总分预览' : '最终人工成绩'}
            </span>
            <strong className="case-total-preview">
              {previewScore}
              <span className="case-total-max"> / {previewMax} 分</span>
            </strong>
          </div>
          <div className="case-banner-meta-row">
            <span className="muted-copy small">
              {initialLabel}：{initialScore == null ? '未保留' : `${initialScore} / ${item.result.max_score} 分`}
            </span>
            {pending && (
              <span className="muted-copy small">
                已完成 {completedCount} / {criteria.length} 项
              </span>
            )}
          </div>
        </div>
        <div className="metric-bar" aria-hidden="true">
          <div
            className={`metric-bar-fill ${previewPct >= 80 ? 'tone-success' : previewPct >= 60 ? 'tone-primary' : 'tone-warning'}`}
            style={{ width: `${previewPct}%` }}
          />
        </div>
        {pending && invalidScoreCount > 0 && (
          <p className="text-danger small case-score-warning" role="alert">
            有 {invalidScoreCount} 项分值超出范围，未计入总分，请先修正
          </p>
        )}
      </div>

      <div className="case-context-stack">
        <div className="case-answer-focus">
          <div className="case-section-label">学员作答正文</div>
          <div className="case-answer-body">{item.answer}</div>
        </div>
        <div className="case-prompt-callout">
          <div className="case-section-label">题目场景与要求</div>
          <p className="case-prompt-text">{item.prompt}</p>
        </div>
      </div>

      <div className="case-criteria-grid">
        {criteria.map((criterion, idx) => {
          const row = scores[idx];
          const parsed = parsedScores[idx];
          const hasValidInt = parsed.valid;
          const outOfRange = parsed.outOfRange;
          return (
            <fieldset className="case-criterion-row" key={idx} disabled={busy || !pending}>
              <div className="case-criterion-head">
                <strong className="case-criterion-title">
                  {idx + 1}. {criterion.criterion}
                </strong>
                <span className="muted-copy small">满分 {criterion.max_score} 分</span>
              </div>

              <p className="case-rule-meta">
                {pending ? initialLabel : '评分记录'}：{criterion.score} / {criterion.max_score} 分
                {criterion.feedback ? ` · ${criterion.feedback}` : ''}
              </p>

              {pending && (
                <div className="case-criterion-inputs">
                  <label className="field">
                    <span>人工评分（0–{criterion.max_score} 整数）</span>
                    <input
                      ref={idx === 0 ? firstScoreRef : undefined}
                      type="number"
                      min={0}
                      max={criterion.max_score}
                      step={1}
                      required
                      placeholder={`0 ~ ${criterion.max_score}`}
                      value={row.score}
                      onChange={(event) => {
                        const nextScores = scores.map((r, i) =>
                          i === idx ? { ...r, score: event.target.value } : r,
                        );
                        onUpdateDraft(item.id, { scores: nextScores, note });
                      }}
                    />
                    {outOfRange && (
                      <span className="text-danger small">
                        请输入 0 到 {criterion.max_score} 之间的整数分值
                      </span>
                    )}
                    {!outOfRange && hasValidInt && (
                      <span className="text-success small">
                        已录入 {row.score} / {criterion.max_score} 分
                      </span>
                    )}
                  </label>

                  <label className="field">
                    <span>分项反馈（必填）</span>
                    <textarea
                      rows={3}
                      maxLength={1000}
                      required
                      placeholder="说明得分依据、亮点与需要改进的具体点"
                      value={row.feedback}
                      onChange={(event) => {
                        const nextScores = scores.map((r, i) =>
                          i === idx ? { ...r, feedback: event.target.value } : r,
                        );
                        onUpdateDraft(item.id, { scores: nextScores, note });
                      }}
                    />
                  </label>
                </div>
              )}
            </fieldset>
          );
        })}
      </div>

      {pending ? (
        <div className="subcard">
          <label className="field">
            <span>总评（选填，最多 2000 字）</span>
            <textarea
              rows={3}
              maxLength={2000}
              disabled={busy}
              placeholder="给出整体改进方向或下一步训练建议"
              value={note}
              onChange={(event) =>
                onUpdateDraft(item.id, { scores, note: event.target.value })
              }
            />
          </label>
          {error && (
            <div className="alert alert-danger" role="alert">
              {error}
            </div>
          )}
          <div className="action-row end">
            {hasDraft && (
              <button
                type="button"
                className="btn btn-ghost"
                disabled={busy}
                onClick={() => onClearDraft(item.id)}
              >
                放弃草稿
              </button>
            )}
            <button type="button" className="btn btn-secondary" disabled={busy} onClick={close}>
              关闭
            </button>
            <button className="btn btn-primary" type="submit" disabled={busy || !valid}>
              {busy
                ? '保存中…'
                : invalidScoreCount > 0
                  ? '请先修正越界分值'
                  : `提交正式成绩（${liveTotal}/${previewMax} 分）`}
            </button>
          </div>
        </div>
      ) : (
        <div className="subcard">
          <h4>改进建议与总评</h4>
          {item.result.suggestions.length > 0 ? (
            <ul className="case-suggestions-list">
              {item.result.suggestions.map((text, idx) => (
                <li key={idx}>{text}</li>
              ))}
            </ul>
          ) : (
            <p className="muted-copy small">暂无额外总评。</p>
          )}
          {error && (
            <div className="alert alert-danger" role="alert">
              {error}
            </div>
          )}
        </div>
      )}
    </form>
  );
}
