import { useEffect, useMemo, useRef, useState } from 'react';
import { fetchCaseSubmissions, submitCaseReview } from '../api';
import type { CaseSubmission } from '../api';
import type { AdminRoleSummary } from '../types';
import { RefreshIcon } from './Icons';
import { formatDateTime, roleDisplayName, StatusBadge } from './StatusBadge';

interface CaseReviewsProps {
  roles: AdminRoleSummary[];
  initialRoleFilter?: string;
  onDataChanged?: () => void;
}

export function CaseReviews({
  roles,
  initialRoleFilter = '',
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
      <div className="panel-header wrap">
        <div>
          <h2 id="case-reviews-title">实战作答复核</h2>
          <p className="muted-copy small">
            按岗位筛选并打开实战作答直达评分台，完成后正式成绩与评语将同步给学员。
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
        <div className="state-box" role="status">
          <span>暂无{status === 'pending' ? '待复核' : '已复核'}的作答。</span>
        </div>
      )}

      {page && page.items.length > 0 && (
        <ul className="case-submission-list">
          {page.items.map((item) => {
            const isSelected = selected?.id === item.id;
            const isPendingMode = item.result.grading_mode === 'rule_pending_review';
            const pct =
              item.result.max_score > 0
                ? Math.min(100, Math.max(0, Math.round((item.result.total_score / item.result.max_score) * 100)))
                : 0;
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
                        status={isPendingMode ? 'rule_pending_review' : 'human_reviewed'}
                        labelOverride={isPendingMode ? '规则初评' : '人工复核'}
                      />
                    </div>
                    <span className="muted-copy small">
                      提交于 {formatDateTime(item.submitted_at)}
                    </span>
                  </div>

                  <p className="case-submission-prompt">{item.prompt}</p>

                  <div className="case-submission-foot">
                    <div className="case-score-summary">
                      <span className="case-score-label">
                        {status === 'pending' ? '规则初评' : '人工成绩'}
                      </span>
                      <strong className="case-score-value">
                        {item.result.total_score} / {item.result.max_score}
                      </strong>
                      <div className="metric-bar metric-bar-sm" aria-hidden="true">
                        <div
                          className={`metric-bar-fill ${pct >= 80 ? 'tone-success' : pct >= 60 ? 'tone-primary' : 'tone-warning'}`}
                          style={{ width: `${pct}%` }}
                        />
                      </div>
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
          close={() => setSelected(null)}
          saved={() => {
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
  close,
  saved,
}: {
  item: CaseSubmission;
  roleName: string;
  close: () => void;
  saved: () => void;
}) {
  const workbenchRef = useRef<HTMLFormElement | null>(null);
  const firstScoreRef = useRef<HTMLInputElement | null>(null);
  const criteria = item.result.rubric_breakdown;
  const [scores, setScores] = useState(() => criteria.map(() => ({ score: '', feedback: '' })));
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const pending = item.result.grading_mode === 'rule_pending_review';
  const initialScore = pending ? item.result.total_score : item.result.initial_assessment?.total_score;

  useEffect(() => {
    const prefersReducedMotion =
      typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const rafId = window.requestAnimationFrame(() => {
      workbenchRef.current?.scrollIntoView({
        behavior: prefersReducedMotion ? 'auto' : 'smooth',
        block: 'start',
      });
      if (pending) {
        firstScoreRef.current?.focus({ preventScroll: true });
      } else {
        workbenchRef.current?.focus({ preventScroll: true });
      }
    });
    return () => window.cancelAnimationFrame(rafId);
  }, [item.id, pending]);
  const valid =
    criteria.length > 0 &&
    scores.every(
      ({ score, feedback }, idx) =>
        /^[0-9]+$/.test(score) && Number(score) <= criteria[idx].max_score && feedback.trim(),
    );

  const liveTotal = scores.reduce(
    (sum, row) => sum + (/^[0-9]+$/.test(row.score) ? Number(row.score) : 0),
    0,
  );
  const completedCount = scores.filter(
    ({ score, feedback }, idx) =>
      /^[0-9]+$/.test(score) && Number(score) <= criteria[idx].max_score && feedback.trim(),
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
            scores.map((row) => ({ score: Number(row.score), feedback: row.feedback.trim() })),
            note.trim(),
          );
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
            <span className="eyebrow" style={{ marginBottom: 0 }}>
              RUBRIC REVIEW WORKBENCH
            </span>
            <span className="pill-meta">{roleName}</span>
            <StatusBadge
              status={pending ? 'rule_pending_review' : 'human_reviewed'}
              labelOverride={pending ? '规则初评' : '人工复核'}
            />
          </div>
          <h3>
            {item.skill_name ?? item.role_id} · 作答与评分
          </h3>
          <p className="muted-copy small">
            提交时间：{formatDateTime(item.submitted_at)} · 记录 ID：
            <code className="code-inline">{item.id}</code>
          </p>
        </div>

        <button type="button" className="btn btn-secondary btn-sm" disabled={busy} onClick={close}>
          关闭工作台
        </button>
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
          <div>
            <span className="field-label">规则初评参考分</span>
            <span className="pill-meta">
              {initialScore == null ? '历史记录未保留初评分' : `${initialScore} / ${item.result.max_score} 分`}
            </span>
          </div>
          {pending && (
            <div>
              <span className="field-label">维度完成度</span>
              <span className="pill-meta">
                {completedCount} / {criteria.length} 项已填写
              </span>
            </div>
          )}
        </div>
        <div className="metric-bar" aria-hidden="true">
          <div
            className={`metric-bar-fill ${previewPct >= 80 ? 'tone-success' : previewPct >= 60 ? 'tone-primary' : 'tone-warning'}`}
            style={{ width: `${previewPct}%` }}
          />
        </div>
      </div>

      <div className="case-context-grid">
        <div className="subcard">
          <h4>题目场景与要求</h4>
          <p className="case-prompt-text">{item.prompt}</p>
        </div>
        <div className="subcard">
          <h4>学员作答正文</h4>
          <pre className="json-pre case-answer-pre">{item.answer}</pre>
        </div>
      </div>

      <div className="case-criteria-grid">
        {criteria.map((criterion, idx) => {
          const row = scores[idx];
          const hasValidInt =
            /^[0-9]+$/.test(row.score) && Number(row.score) <= criterion.max_score;
          const outOfRange =
            row.score !== '' && (!/^[0-9]+$/.test(row.score) || Number(row.score) > criterion.max_score);
          return (
            <fieldset className="subcard case-criterion-card" key={idx} disabled={busy || !pending}>
              <legend className="case-criterion-legend">
                <span>
                  {idx + 1}. {criterion.criterion}
                </span>
                <span className="pill-meta">满分 {criterion.max_score} 分</span>
              </legend>

              <div className="case-rule-callout">
                <span className="pill-meta">
                  {pending ? '规则初评' : '人工评分'} {criterion.score} / {criterion.max_score} 分
                </span>
                <p className="muted-copy small">{criterion.feedback}</p>
              </div>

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
                      onChange={(event) =>
                        setScores((rows) =>
                          rows.map((r, i) => (i === idx ? { ...r, score: event.target.value } : r)),
                        )
                      }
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
                      onChange={(event) =>
                        setScores((rows) =>
                          rows.map((r, i) => (i === idx ? { ...r, feedback: event.target.value } : r)),
                        )
                      }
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
              onChange={(event) => setNote(event.target.value)}
            />
          </label>
          {error && (
            <div className="alert alert-danger" role="alert">
              {error}
            </div>
          )}
          <div className="action-row end">
            <button type="button" className="btn btn-secondary" disabled={busy} onClick={close}>
              取消
            </button>
            <button className="btn btn-primary" type="submit" disabled={busy || !valid}>
              {busy ? '保存中…' : `提交正式成绩（${liveTotal}/${previewMax} 分）`}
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
