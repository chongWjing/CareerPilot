import { useCallback, useEffect, useState } from 'react';
import { fetchAdminEvaluations } from '../api';
import type { EvaluationSection, EvaluationsPayload } from '../types';
import { formatDateTime } from './StatusBadge';

const METRIC_LABELS: Record<string, string> = {
  recall_at_5: 'Recall@5',
  'recall@5': 'Recall@5',
  recall_at_3: 'Recall@3',
  'recall@3': 'Recall@3',
  hit_at_5: 'Hit@5',
  'hit@5': 'Hit@5',
  mrr_at_5: 'MRR@5',
  'mrr@5': 'MRR@5',
  mrr: 'MRR',
  ndcg_at_5: 'nDCG@5',
  'ndcg@5': 'nDCG@5',
  cross_role_rate: '跨岗误召率',
  cross_role_leakage_rate: '跨岗误召率',
  cross_role_bleed_rate: '跨岗误召率',
  bleed_rate: '跨岗误召率',
  avg_latency_ms: '平均耗时 (ms)',
  latency_ms: '耗时 (ms)',
  p95_latency_ms: 'P95 耗时 (ms)',
  query_count: '查询数',
  expected_query_count: '应评测查询数',
  case_count: '已评测样本数',
  expected_case_count: '应评测样本数',
  labeled_count: '有标注样本数',
  status: '状态',
  reason: '原因',
  sample_count: '样本数',
  count: '样本数',
  accuracy: '准确率',
  precision: '精确率',
  recall: '召回率',
  f1: 'F1 分数',
  issue_detection_rate: '问题检出率',
  false_positive_rate: '误判率',
  misjudgment_rate: '误判率',
  avg_rework_rounds: '平均返工轮数',
  rework_rate: '返工率',
  role_filter: '岗位过滤',
};

function isPercentageMetric(key: string, value: unknown): boolean {
  return (
    typeof value === 'number' &&
    Number.isFinite(value) &&
    value >= 0 &&
    value <= 1 &&
    (key.includes('rate') ||
      key.includes('recall') ||
      key.includes('precision') ||
      key.includes('accuracy') ||
      key.includes('f1') ||
      key.startsWith('hit_at') ||
      key.startsWith('hit@'))
  );
}

function isInverseMetric(key: string): boolean {
  return (
    key.includes('cross_role') ||
    key.includes('leakage') ||
    key.includes('bleed') ||
    key.includes('false_positive') ||
    key.includes('misjudgment') ||
    key.includes('rework_rate')
  );
}

function formatMetricValue(key: string, value: unknown): string {
  if (value === null || value === undefined) return '—';
  if (typeof value === 'boolean') return value ? '开启' : '关闭';
  if (typeof value === 'number') {
    if (key.includes('latency') || key.endsWith('_ms')) {
      return `${value.toFixed(1)} ms`;
    }
    if (key.includes('count') || key === 'samples') {
      return String(Math.round(value));
    }
    if (key.includes('mrr') || key.includes('ndcg')) {
      return value.toFixed(3);
    }
    if (isPercentageMetric(key, value)) {
      return `${(value * 100).toFixed(1)}%`;
    }
    return Number.isInteger(value) ? String(value) : value.toFixed(3);
  }
  if (typeof value === 'string') {
    const labels: Record<string, string> = {
      completed: '已完成', skipped: '缺测', incomplete: '部分完成',
      no_chunk_embeddings_in_db: '知识库尚无可用向量',
      incomplete_semantic_coverage: '部分查询未能运行向量检索',
      incomplete_semantic_review_coverage: '部分样本未取得有效模型响应',
    };
    return labels[value] ?? value;
  }
  return JSON.stringify(value);
}

function MetricCell({ colKey, value }: { colKey: string; value: unknown }) {
  if (value === null || value === undefined) {
    return <span className="muted-copy">—</span>;
  }

  if (colKey === 'status' && typeof value === 'string') {
    const tone =
      value === 'completed' || value === 'ok'
        ? 'success'
        : value === 'incomplete' || value === 'partial'
          ? 'warning'
          : 'muted';
    return (
      <span className={`badge badge-${tone} eval-status-pill`}>
        <i aria-hidden="true" />
        {formatMetricValue(colKey, value)}
      </span>
    );
  }

  if (colKey === 'reason' && typeof value === 'string') {
    return <span className="pill-meta">{formatMetricValue(colKey, value)}</span>;
  }

  if (typeof value === 'number' && isPercentageMetric(colKey, value)) {
    const pct = Math.max(0, Math.min(100, value * 100));
    const inverse = isInverseMetric(colKey);
    const toneClass = inverse
      ? value === 0
        ? 'tone-success'
        : value > 0.15
          ? 'tone-danger'
          : 'tone-warning'
      : value >= 0.8
        ? 'tone-success'
        : value >= 0.5
          ? 'tone-primary'
          : 'tone-warning';

    return (
      <div className="metric-cell">
        <div className="metric-cell-head">
          <strong>{formatMetricValue(colKey, value)}</strong>
        </div>
        <div className="metric-bar metric-bar-sm" aria-hidden="true">
          <div
            className={`metric-bar-fill ${toneClass}`}
            style={{ width: `${pct}%` }}
          />
        </div>
      </div>
    );
  }

  return <strong>{formatMetricValue(colKey, value)}</strong>;
}

function SectionPanel({ section }: { section: EvaluationSection }) {
  const columns = Array.from(
    new Set(section.rows.flatMap((row) => Object.keys(row.metrics))),
  );

  return (
    <section className="panel">
      <div className="panel-header">
        <div>
          <h2>{section.title}</h2>
          <p className="muted-copy small">
            {section.source_file ? (
              <>
                产物路径：<code>{section.source_file}</code>
              </>
            ) : (
              '实测评测对比'
            )}
            {section.generated_at ? ` · 生成时间：${formatDateTime(section.generated_at)}` : ''}
          </p>
        </div>
        <span
          className={`badge badge-${
            section.status === 'ok' || section.status === 'completed'
              ? 'success'
              : section.status === 'partial'
                ? 'warning'
                : 'muted'
          }`}
        >
          <i aria-hidden="true" />
          {section.status === 'not_run' ? '尚未运行' : section.status === 'partial' ? '部分模式缺测' : '实测结果'}
        </span>
      </div>

      {section.summary_notes && <p className="muted-copy">{section.summary_notes}</p>}

      {section.status === 'not_run' || section.rows.length === 0 ? (
        <div className="state-box" role="status">
          <span>该组对比实验尚未产出实测结果（status: {section.status}），暂不展示模拟指标。</span>
        </div>
      ) : (
        <div className="table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th>实验方案 / 模式</th>
                {columns.map((col) => (
                  <th key={col}>{METRIC_LABELS[col.toLowerCase()] ?? col}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {section.rows.map((row) => (
                <tr key={row.name}>
                  <td>
                    <div className="cell-title">{row.name}</div>
                  </td>
                  {columns.map((col) => (
                    <td key={col}>
                      <MetricCell colKey={col.toLowerCase()} value={row.metrics[col]} />
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {section.samples.length > 0 && (
        <details className="eval-samples">
          <summary>查看逐条样本与失败案例明细（{section.samples.length} 条）</summary>
          <pre className="json-pre">{JSON.stringify(section.samples, null, 2)}</pre>
        </details>
      )}
    </section>
  );
}

export function EvaluationsTab() {
  const [payload, setPayload] = useState<EvaluationsPayload | null>(null);
  const [loadState, setLoadState] = useState<'loading' | 'ready' | 'error'>('loading');
  const [loadError, setLoadError] = useState<string | null>(null);

  const loadEvaluations = useCallback(async (signal?: AbortSignal) => {
    setLoadState('loading');
    setLoadError(null);
    try {
      const data = await fetchAdminEvaluations(signal);
      if (signal?.aborted) return;
      setPayload(data);
      setLoadState('ready');
    } catch (err) {
      if (signal?.aborted) return;
      setLoadError(err instanceof Error ? err.message : '评测结果加载失败');
      setLoadState('error');
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    void loadEvaluations(controller.signal);
    return () => controller.abort();
  }, [loadEvaluations]);

  return (
    <div className="tab-stack">
      <div className="page-head">
        <div>
          <h1>实验与评测</h1>
          <p className="muted-copy">
            直接读取服务端 <code>evaluation/results/</code> 下的真实实验产物，展示检索对比与审核对照评测，不构造任何假数据。
          </p>
        </div>

        <button
          type="button"
          className="btn btn-secondary"
          onClick={() => void loadEvaluations()}
          disabled={loadState === 'loading'}
        >
          {loadState === 'loading' ? '读取中…' : '重新读取产物'}
        </button>
      </div>

      {loadState === 'loading' && (
        <div className="panel">
          <div className="state-box" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>正在读取最新评测结果…</span>
          </div>
        </div>
      )}

      {loadState === 'error' && (
        <div className="panel">
          <div className="alert alert-danger row-between" role="alert">
            <span>{loadError ?? '无法读取评测接口'}</span>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={() => void loadEvaluations()}
            >
              重试
            </button>
          </div>
        </div>
      )}

      {loadState === 'ready' && payload && payload.status === 'not_run' && (
        <section className="panel empty-eval-card" aria-labelledby="eval-empty-heading">
          <div className="panel-header">
            <div>
              <h2 id="eval-empty-heading">尚未运行正式对比实验</h2>
              <p className="muted-copy">
                接口 <code>GET /api/v1/admin/evaluations</code> 返回状态为{' '}
                <code>not_run</code>。
                {payload.message ? ` ${payload.message}` : ''}
              </p>
            </div>
            <span className="badge badge-muted">
              <i aria-hidden="true" />
              not_run
            </span>
          </div>

          <div className="empty-eval-grid">
            <article className="subcard">
              <h3>1. 检索方式与岗位感知对照</h3>
              <p className="muted-copy small">
                固定语料与标注问句集，实测对比 BM25、纯向量、RRF 混合检索及岗位过滤开启前后的
                Recall@5、MRR@5、nDCG@5、跨岗误召率与延迟。
              </p>
            </article>
            <article className="subcard">
              <h3>2. 规则审核与语义审核对照</h3>
              <p className="muted-copy small">
                在固定草稿与证据样本上比较纯规则审核与规则+语义审核的问题检出率、误判率、耗时与返工轮数。
              </p>
            </article>
          </div>

          <p className="muted-copy small">
            请在后端运行评测命令生成 <code>evaluation/results/</code> 实测文件后点击右上角“重新读取产物”。
          </p>
        </section>
      )}

      {loadState === 'ready' && payload && payload.status !== 'not_run' && (
        <>
          {payload.retrieval && <SectionPanel section={payload.retrieval} />}
          {payload.review && <SectionPanel section={payload.review} />}
          {payload.extraSections.map((sec, idx) => (
            <SectionPanel key={`${sec.title}-${idx}`} section={sec} />
          ))}
        </>
      )}
    </div>
  );
}
