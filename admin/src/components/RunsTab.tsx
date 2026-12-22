import { FormEvent, useCallback, useEffect, useMemo, useState } from 'react';
import {
  fetchAdminRunDetail,
  fetchAdminRuns,
  submitRunReview,
} from '../api';
import { formatSourceLabel } from '../ragSource';
import type {
  AdminRoleSummary,
  AgentEventItem,
  AgentRunDetail,
  AgentRunSummary,
} from '../types';
import { formatDateTime, roleDisplayName, StatusBadge, truncateId } from './StatusBadge';

interface RunsTabProps {
  roles: AdminRoleSummary[];
  initialRoleFilter?: string;
}

const PIPELINE_STAGES: Array<{ key: string; label: string }> = [
  { key: 'retrieving', label: '检索召回' },
  { key: 'generating', label: '内容生成' },
  { key: 'reviewing', label: '规则与语义审核' },
  { key: 'arbitrating', label: '仲裁决策' },
  { key: 'published', label: '已发布' },
];

function formatEventMessage(event: AgentEventItem): string {
  const data = event.data;
  const candidate =
    data.message ?? data.note ?? data.reason ?? data.summary ?? data.detail ?? data.error_message;
  if (typeof candidate === 'string' && candidate.trim()) return candidate.trim();
  return `${event.kind} · ${event.stage || '状态更新'}`;
}

function renderReportValue(val: unknown): string {
  if (val === null || val === undefined) return '—';
  if (typeof val === 'boolean') return val ? '通过 / 是' : '未通过 / 否';
  if (typeof val === 'string' || typeof val === 'number') return String(val);
  return JSON.stringify(val);
}

function extractReportFindings(report: Record<string, unknown>): Array<{ group: string; item: unknown }> {
  const keys = ['issues', 'findings', 'claims', 'semantic_checks', 'structural_checks', 'checks', 'warnings'];
  const collected: Array<{ group: string; item: unknown }> = [];
  for (const key of keys) {
    const val = report[key];
    if (Array.isArray(val)) {
      for (const item of val) {
        collected.push({ group: key, item });
      }
    }
  }
  return collected;
}

export function RunsTab({ roles, initialRoleFilter = '' }: RunsTabProps) {
  const [roleFilter, setRoleFilter] = useState(initialRoleFilter);
  const [statusFilter, setStatusFilter] = useState('');
  const [runs, setRuns] = useState<AgentRunSummary[]>([]);
  const [listState, setListState] = useState<'loading' | 'ready' | 'error'>('loading');
  const [listError, setListError] = useState<string | null>(null);

  const [selectedRunId, setSelectedRunId] = useState<string | null>(null);
  const [detail, setDetail] = useState<AgentRunDetail | null>(null);
  const [detailState, setDetailState] = useState<'idle' | 'loading' | 'ready' | 'error'>('idle');
  const [detailError, setDetailError] = useState<string | null>(null);

  const [reviewNote, setReviewNote] = useState('');
  const [reviewing, setReviewing] = useState(false);
  const [reviewError, setReviewError] = useState<string | null>(null);
  const [reviewSuccess, setReviewSuccess] = useState<string | null>(null);

  const roleMap = useMemo(() => new Map(roles.map((r) => [r.id, r.name])), [roles]);

  useEffect(() => {
    if (initialRoleFilter) setRoleFilter(initialRoleFilter);
  }, [initialRoleFilter]);

  const loadRuns = useCallback(
    async (signal?: AbortSignal) => {
      setListState('loading');
      setListError(null);
      try {
        const items = await fetchAdminRuns(
          {
            roleId: roleFilter || undefined,
            status: statusFilter || undefined,
          },
          signal,
        );
        if (signal?.aborted) return;
        setRuns(items);
        setListState('ready');
      } catch (err) {
        if (signal?.aborted) return;
        setListError(err instanceof Error ? err.message : '训练运行列表加载失败');
        setListState('error');
      }
    },
    [roleFilter, statusFilter],
  );

  useEffect(() => {
    const controller = new AbortController();
    void loadRuns(controller.signal);
    return () => controller.abort();
  }, [loadRuns]);

  const loadRunDetail = useCallback(async (runId: string, signal?: AbortSignal) => {
    setDetailState('loading');
    setDetailError(null);
    setReviewError(null);
    setReviewSuccess(null);
    try {
      const res = await fetchAdminRunDetail(runId, signal);
      if (signal?.aborted) return;
      setDetail(res);
      setReviewNote(res.resource?.manual_review_note ?? res.run.manual_review_note ?? '');
      setDetailState('ready');
    } catch (err) {
      if (signal?.aborted) return;
      setDetailError(err instanceof Error ? err.message : '运行详情加载失败');
      setDetailState('error');
    }
  }, []);

  useEffect(() => {
    if (!selectedRunId) {
      setDetail(null);
      setDetailState('idle');
      return;
    }
    const controller = new AbortController();
    void loadRunDetail(selectedRunId, controller.signal);
    return () => controller.abort();
  }, [selectedRunId, loadRunDetail]);

  useEffect(() => {
    if (!selectedRunId) return;
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        setSelectedRunId(null);
      }
    }
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [selectedRunId]);

  async function handleReviewAction(action: 'approve' | 'reject', event?: FormEvent) {
    event?.preventDefault();
    if (!selectedRunId) return;
    const trimmed = reviewNote.trim();
    if (action === 'reject' && !trimmed) {
      setReviewError('驳回运行产物时请填写具体的复核意见或驳回原因');
      return;
    }

    setReviewing(true);
    setReviewError(null);
    setReviewSuccess(null);
    try {
      await submitRunReview(
        selectedRunId,
        action,
        trimmed || (action === 'approve' ? '人工复核通过' : ''),
      );
      setReviewSuccess(action === 'approve' ? '已人工复核通过并更新发布状态' : '已驳回本次生成结果');
      await loadRunDetail(selectedRunId);
      void loadRuns();
    } catch (err) {
      setReviewError(err instanceof Error ? err.message : '人工复核提交失败');
    } finally {
      setReviewing(false);
    }
  }

  return (
    <div className="tab-stack">
      <div className="page-head">
        <div>
          <h1>训练运行与复核</h1>
          <p className="muted-copy">
            追踪多智能体资源生成任务的状态、阶段、返工轮次、结构/语义审核报告，并执行人工复核发布或驳回。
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
            <span>运行状态</span>
            <select value={statusFilter} onChange={(e) => setStatusFilter(e.target.value)}>
              <option value="">全部状态</option>
              <option value="queued">排队中 (queued)</option>
              <option value="running">运行中 (running)</option>
              <option value="published">已发布 (published)</option>
              <option value="rejected">已驳回 (rejected)</option>
              <option value="failed">失败 (failed)</option>
              <option value="interrupted">已中断 (interrupted)</option>
            </select>
          </label>

          <button
            type="button"
            className="btn btn-secondary"
            onClick={() => void loadRuns()}
            disabled={listState === 'loading'}
          >
            刷新
          </button>
        </div>
      </div>

      <section className="panel" aria-labelledby="runs-table-heading">
        <div className="panel-header">
          <div>
            <h2 id="runs-table-heading">多智能体训练运行队列</h2>
            <p className="muted-copy small">
              共 {runs.length} 条运行记录 · 点击“查看详情”可展开事件时间线、审核报告与人工复核
            </p>
          </div>
        </div>

        {listState === 'loading' && (
          <div className="state-box" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>正在加载运行记录…</span>
          </div>
        )}

        {listState === 'error' && (
          <div className="alert alert-danger row-between" role="alert">
            <span>{listError ?? '运行记录加载失败'}</span>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={() => void loadRuns()}
            >
              重试
            </button>
          </div>
        )}

        {listState === 'ready' && runs.length === 0 && (
          <div className="state-box state-box-illustrated" role="status">
            <img src="/assets/empty-state.png" alt="" aria-hidden="true" className="empty-state-art" />
            <span>当前筛选条件下暂无训练运行记录。</span>
          </div>
        )}

        {listState === 'ready' && runs.length > 0 && (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>运行 ID</th>
                  <th>岗位 / 任务</th>
                  <th>状态</th>
                  <th>当前阶段</th>
                  <th>返工次数</th>
                  <th>异常或复核备注</th>
                  <th>更新时间</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                {runs.map((run) => (
                  <tr
                    key={run.id}
                    className={selectedRunId === run.id ? 'is-selected' : undefined}
                  >
                    <td>
                      <code className="code-inline" title={run.id}>
                        {truncateId(run.id)}
                      </code>
                      {run.retry_of_run_id && (
                        <span className="cell-sub">重试自 {truncateId(run.retry_of_run_id)}</span>
                      )}
                    </td>
                    <td>
                      <div className="cell-title">
                        {run.task_title || `任务 ${truncateId(run.task_id)}`}
                      </div>
                      <span className="cell-sub">
                        {roleDisplayName(run.role_id, roleMap)}
                        {run.user_email ? ` · ${run.user_email}` : ''}
                      </span>
                    </td>
                    <td>
                      <StatusBadge status={run.status} />
                    </td>
                    <td>
                      <code className="code-inline">{run.stage}</code>
                    </td>
                    <td>
                      <strong>{run.rework_count}</strong>
                    </td>
                    <td className="note-cell">
                      {run.status === 'rejected' ? (
                        <span className="text-danger">
                          {run.error_message || run.manual_review_note || '已人工驳回'}
                        </span>
                      ) : run.error_message ? (
                        <span className="text-danger">{run.error_message}</span>
                      ) : run.manual_review_note ? (
                        <span>{run.manual_review_note}</span>
                      ) : run.published === true ? (
                        <span className="text-success">资源已发布</span>
                      ) : run.published === false ? (
                        <span className="text-warning">未发布 / 待复核</span>
                      ) : (
                        '—'
                      )}
                    </td>
                    <td>{formatDateTime(run.updated_at)}</td>
                    <td>
                      <button
                        type="button"
                        className="btn btn-secondary btn-sm"
                        onClick={() => setSelectedRunId(run.id)}
                      >
                        查看详情
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {selectedRunId && (
        <div
          className="drawer-backdrop"
          role="presentation"
          onClick={(event) => {
            if (event.target === event.currentTarget) setSelectedRunId(null);
          }}
        >
          <aside
            className="drawer-panel"
            role="dialog"
            aria-modal="true"
            aria-labelledby="run-drawer-title"
          >
            <div className="drawer-head">
              <div>
                <span className="eyebrow">AGENT RUN INSPECTION</span>
                <h2 id="run-drawer-title">运行详情与人工复核</h2>
                <code className="code-inline">{selectedRunId}</code>
              </div>
              <button
                type="button"
                className="btn btn-secondary btn-sm"
                onClick={() => setSelectedRunId(null)}
              >
                关闭
              </button>
            </div>

            {detailState === 'loading' && (
              <div className="state-box" role="status">
                <span className="spinner" aria-hidden="true" />
                <span>正在加载运行轨迹与审核报告…</span>
              </div>
            )}

            {detailState === 'error' && (
              <div className="alert alert-danger row-between" role="alert">
                <span>{detailError ?? '无法读取运行详情'}</span>
                <button
                  type="button"
                  className="btn btn-secondary btn-sm"
                  onClick={() => void loadRunDetail(selectedRunId)}
                >
                  重试
                </button>
              </div>
            )}

            {detailState === 'ready' && detail && (
              <div className="drawer-body">
                <section className="subcard">
                  <div className="row-between wrap">
                    <div className="badge-row">
                      <StatusBadge status={detail.run.status} />
                      <span className="pill-meta">阶段：{detail.run.stage}</span>
                      <span className="pill-meta">返工：{detail.run.rework_count} 次</span>
                    </div>
                    <span className="muted-copy small">
                      更新于 {formatDateTime(detail.run.updated_at)}
                    </span>
                  </div>

                  <dl className="meta-dl">
                    <div>
                      <dt>目标岗位</dt>
                      <dd>{roleDisplayName(detail.run.role_id, roleMap)}</dd>
                    </div>
                    <div>
                      <dt>关联任务</dt>
                      <dd>{detail.run.task_title || detail.run.task_id}</dd>
                    </div>
                    <div>
                      <dt>创建时间</dt>
                      <dd>{formatDateTime(detail.run.created_at)}</dd>
                    </div>
                    <div>
                      <dt>资源发布</dt>
                      <dd>
                        {detail.resource
                          ? detail.resource.published
                            ? '已发布'
                            : '未发布'
                          : '暂无生成资源'}
                      </dd>
                    </div>
                  </dl>

                  {detail.run.error_message && (
                    <div className="alert alert-danger" role="alert">
                      <strong>{detail.run.status === 'rejected' ? '驳回原因：' : '失败原因：'}</strong>
                      {detail.run.error_message}
                    </div>
                  )}
                </section>

                <section className="subcard">
                  <h3>智能体协作阶段与事件时间线（agent_events）</h3>
                  <div className="stage-strip" aria-label="阶段进度">
                    {PIPELINE_STAGES.map((stage) => {
                      const isRejected = detail.run.status === 'rejected';
                      const seen =
                        (stage.key === 'published' && detail.run.status === 'published') ||
                        detail.events.some((e) =>
                          e.stage.toLowerCase().includes(stage.key.slice(0, 5)),
                        );
                      const isCurrent =
                        (!isRejected && stage.key === 'published' && detail.run.status === 'published') ||
                        (!isRejected && detail.run.stage.toLowerCase().includes(stage.key.slice(0, 5)));
                      return (
                        <div
                          key={stage.key}
                          className={`stage-chip ${isCurrent ? 'is-active' : seen ? 'is-done' : ''}`}
                        >
                          {stage.label}
                        </div>
                      );
                    })}
                    {detail.run.status === 'rejected' && (
                      <div className="stage-chip is-active">已驳回</div>
                    )}
                  </div>

                  {detail.events.length === 0 ? (
                    <p className="muted-copy small">暂无持久化事件记录。</p>
                  ) : (
                    <ol className="timeline-list">
                      {detail.events.map((ev) => (
                        <li key={ev.seq} className={`timeline-item kind-${ev.kind}`}>
                          <div className="timeline-meta">
                            <span className="pill-meta">#{ev.seq}</span>
                            <code className="code-inline">{ev.kind}</code>
                            <code className="code-inline">{ev.stage}</code>
                            <span className="muted-copy small">
                              {formatDateTime(ev.created_at)}
                            </span>
                          </div>
                          <p className="timeline-msg">{formatEventMessage(ev)}</p>
                          {Object.keys(ev.data).length > 0 && (
                            <details className="timeline-json">
                              <summary>查看事件载荷</summary>
                              <pre>{JSON.stringify(ev.data, null, 2)}</pre>
                            </details>
                          )}
                        </li>
                      ))}
                    </ol>
                  )}
                </section>

                <section className="subcard">
                  <h3>质量与审核报告</h3>
                  {detail.review_report ? (
                    <div className="review-report-box">
                      <dl className="meta-dl">
                        {Object.entries(detail.review_report)
                          .filter(([, value]) => !Array.isArray(value) && typeof value !== 'object')
                          .map(([key, value]) => (
                            <div key={key}>
                              <dt>{key}</dt>
                              <dd>{renderReportValue(value)}</dd>
                            </div>
                          ))}
                      </dl>
                      {extractReportFindings(detail.review_report).length > 0 && (
                        <ul className="findings-list">
                          {extractReportFindings(detail.review_report).map(({ group, item }, idx) => {
                            if (item && typeof item === 'object' && !Array.isArray(item)) {
                              const rec = item as Record<string, unknown>;
                              const headline =
                                rec.claim ?? rec.message ?? rec.issue ?? rec.name ?? rec.check ?? group;
                              const verdict = rec.verdict ?? rec.status ?? rec.result ?? rec.passed;
                              const detailText = rec.reason ?? rec.suggestion ?? rec.detail ?? rec.evidence;
                              return (
                                <li key={`${group}-${idx}`}>
                                  <div className="row-between wrap">
                                    <strong>{String(headline)}</strong>
                                    <span className="pill-meta">
                                      {group}
                                      {verdict !== undefined ? ` · ${renderReportValue(verdict)}` : ''}
                                    </span>
                                  </div>
                                  {detailText !== undefined && detailText !== null && (
                                    <p className="muted-copy small">{renderReportValue(detailText)}</p>
                                  )}
                                </li>
                              );
                            }
                            return (
                              <li key={`${group}-${idx}`}>
                                <span className="pill-meta">{group}</span>{' '}
                                <span>{renderReportValue(item)}</span>
                              </li>
                            );
                          })}
                        </ul>
                      )}
                      <details>
                        <summary>展开完整审核报告结构</summary>
                        <pre className="json-pre">
                          {JSON.stringify(detail.review_report, null, 2)}
                        </pre>
                      </details>
                    </div>
                  ) : (
                    <p className="muted-copy small">本次运行尚未生成结构化审核报告。</p>
                  )}

                  {detail.resource && (
                    <details className="resource-preview">
                      <summary>预览生成讲义与实战指南（{detail.resource.title}）</summary>
                      {detail.resource.lecture_markdown && (
                        <>
                          <h4>讲义内容</h4>
                          <pre className="json-pre">{detail.resource.lecture_markdown}</pre>
                        </>
                      )}
                      {detail.resource.case_guide_markdown && (
                        <>
                          <h4>实战指南</h4>
                          <pre className="json-pre">{detail.resource.case_guide_markdown}</pre>
                        </>
                      )}
                    </details>
                  )}

                  {detail.citations.length > 0 && (
                    <details className="resource-preview">
                      <summary>核对证据引用（{detail.citations.length} 条）</summary>
                      <ul className="citation-list">
                        {detail.citations.map((cit, idx) => (
                          <li key={cit.id || `${cit.citation_index}-${idx}`}>
                            <strong>
                              [{cit.citation_index}] {formatSourceLabel(cit.title)}
                            </strong>
                            <span> · {cit.heading || '正文'}</span>
                            <div>
                              <code className="code-inline">
                                {cit.source_path}:{cit.start_line}
                              </code>
                            </div>
                            <p className="muted-copy small">{cit.snippet}</p>
                          </li>
                        ))}
                      </ul>
                    </details>
                  )}
                </section>

                <section className="subcard" aria-labelledby="manual-review-heading">
                  <h3 id="manual-review-heading">人工复核操作</h3>
                  <p className="muted-copy small">
                    调用 <code>POST /api/v1/admin/runs/{truncateId(selectedRunId)}/review</code>{' '}
                    人工决定发布或驳回，审核意见将随资源持久化记录。
                  </p>

                  {reviewError && (
                    <div className="alert alert-danger" role="alert">
                      {reviewError}
                    </div>
                  )}
                  {reviewSuccess && (
                    <div className="alert alert-success" role="status">
                      {reviewSuccess}
                    </div>
                  )}

                  <form
                    className="stack-form"
                    onSubmit={(e) => void handleReviewAction('approve', e)}
                  >
                    {detail.run.status === 'queued' || detail.run.status === 'running' ? (
                      <div className="alert alert-warning" role="status">
                        运行尚未结束，完成后可执行人工复核。
                      </div>
                    ) : !detail.resource ? (
                      <div className="alert alert-warning" role="status">
                        该运行暂无生成产物，无法审核通过并发布（仍可填写意见并驳回）。
                      </div>
                    ) : null}
                    <label className="field">
                      <span>复核意见 / 驳回原因</span>
                      <textarea
                        rows={3}
                        value={reviewNote}
                        onChange={(e) => setReviewNote(e.target.value)}
                        placeholder="填写人工核验依据、修改建议或驳回原因（驳回时必填）"
                        disabled={reviewing}
                      />
                    </label>
                    <div className="action-row">
                      <button
                        type="submit"
                        className="btn btn-success"
                        disabled={
                          reviewing ||
                          !detail.resource ||
                          detail.run.status === 'queued' ||
                          detail.run.status === 'running'
                        }
                      >
                        {reviewing ? '提交中…' : '通过并发布'}
                      </button>
                      <button
                        type="button"
                        className="btn btn-danger"
                        disabled={
                          reviewing ||
                          detail.run.status === 'queued' ||
                          detail.run.status === 'running'
                        }
                        onClick={() => void handleReviewAction('reject')}
                      >
                        {reviewing ? '提交中…' : '驳回产物'}
                      </button>
                    </div>
                  </form>
                </section>
              </div>
            )}
          </aside>
        </div>
      )}
    </div>
  );
}
