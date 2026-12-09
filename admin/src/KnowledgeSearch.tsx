import { useEffect, useState } from 'react';
import { fetchPublicRoles, searchRoleKnowledge } from './api';
import { StatusBadge } from './components/StatusBadge';
import { formatSourceLabel } from './ragSource';
import type { AdminRoleSummary, KnowledgeHit, RetrievalMode } from './types';

interface KnowledgeSearchProps {
  roles?: AdminRoleSummary[];
  selectedRoleId?: string;
}

type SearchResult =
  | { status: 'idle' }
  | { status: 'loading' }
  | { status: 'error'; message: string }
  | {
      status: 'ready';
      hits: KnowledgeHit[];
      query: string;
      requestedMode: RetrievalMode;
      effectiveMode?: string;
      activeBranches?: number;
    };

export default function KnowledgeSearch({
  roles: providedRoles,
  selectedRoleId,
}: KnowledgeSearchProps) {
  const [rolesState, setRolesState] = useState<
    { status: 'loading' | 'error'; error?: string } | { status: 'ready'; items: AdminRoleSummary[] }
  >(() =>
    providedRoles && providedRoles.length > 0
      ? { status: 'ready', items: providedRoles }
      : { status: 'loading' },
  );
  const [rolesAttempt, setRolesAttempt] = useState(0);
  const [roleId, setRoleId] = useState(selectedRoleId || providedRoles?.[0]?.id || '');
  const [mode, setMode] = useState<RetrievalMode>('auto');
  const [query, setQuery] = useState('');
  const [request, setRequest] = useState<{
    roleId: string;
    query: string;
    mode: RetrievalMode;
    attempt: number;
  } | null>(null);
  const [result, setResult] = useState<SearchResult>({ status: 'idle' });

  useEffect(() => {
    if (providedRoles && providedRoles.length > 0) {
      setRolesState({ status: 'ready', items: providedRoles });
      setRoleId((current) => {
        if (selectedRoleId && providedRoles.some((r) => r.id === selectedRoleId)) {
          return selectedRoleId;
        }
        if (current && providedRoles.some((r) => r.id === current)) {
          return current;
        }
        return providedRoles[0].id;
      });
      return;
    }

    const controller = new AbortController();
    setRolesState({ status: 'loading' });
    void fetchPublicRoles(controller.signal)
      .then((items) => {
        if (controller.signal.aborted) return;
        setRolesState({ status: 'ready', items });
        setRoleId((current) =>
          current && items.some((r) => r.id === current) ? current : items[0]?.id ?? '',
        );
      })
      .catch((err) => {
        if (!controller.signal.aborted) {
          setRolesState({
            status: 'error',
            error: err instanceof Error ? err.message : '岗位列表加载失败',
          });
        }
      });
    return () => controller.abort();
  }, [providedRoles, selectedRoleId, rolesAttempt]);

  useEffect(() => {
    if (selectedRoleId) {
      setRoleId(selectedRoleId);
    }
  }, [selectedRoleId]);

  useEffect(() => {
    if (!request) return;
    const controller = new AbortController();
    setResult({ status: 'loading' });
    void searchRoleKnowledge(request.roleId, request.query, request.mode, controller.signal)
      .then((meta) => {
        if (controller.signal.aborted) return;
        setResult({
          status: 'ready',
          hits: meta.results,
          query: request.query,
          requestedMode: request.mode,
          effectiveMode: meta.mode,
          activeBranches: meta.active_branches,
        });
      })
      .catch((err) => {
        if (!controller.signal.aborted) {
          setResult({
            status: 'error',
            message: err instanceof Error ? err.message : '检索失败，请重试。',
          });
        }
      });
    return () => controller.abort();
  }, [request]);

  function submitSearch() {
    const term = query.trim();
    if (!roleId || !term) return;
    setRequest((prev) => ({
      roleId,
      query: term,
      mode,
      attempt: (prev?.attempt ?? 0) + 1,
    }));
  }

  return (
    <section className="panel knowledge-search" aria-labelledby="knowledge-heading">
      <div className="panel-header">
        <div>
          <h2 id="knowledge-heading">岗位资料检索调试</h2>
          <p className="muted-copy small">
            按岗位验证词法（BM25）、混合（RRF）或自动检索召回结果，并核对原文路径与行号。
          </p>
        </div>
      </div>

      {rolesState.status === 'loading' && (
        <div className="state-box" role="status">
          <span className="spinner" aria-hidden="true" />
          <span>正在加载岗位…</span>
        </div>
      )}

      {rolesState.status === 'error' && (
        <div className="alert alert-danger row-between" role="alert">
          <span>{rolesState.error ?? '岗位列表加载失败。'}</span>
          <button
            className="btn btn-secondary btn-sm"
            type="button"
            onClick={() => setRolesAttempt((value) => value + 1)}
          >
            重新加载
          </button>
        </div>
      )}

      {rolesState.status === 'ready' && rolesState.items.length === 0 && (
        <p className="muted-copy" role="status">
          还没有可检索的岗位。
        </p>
      )}

      {rolesState.status === 'ready' && rolesState.items.length > 0 && (
        <form
          className="knowledge-form"
          onSubmit={(event) => {
            event.preventDefault();
            submitSearch();
          }}
        >
          <label className="field">
            <span>岗位</span>
            <select
              value={roleId}
              onChange={(event) => {
                setRoleId(event.target.value);
                setRequest(null);
                setResult({ status: 'idle' });
              }}
            >
              {rolesState.items.map((role) => (
                <option key={role.id} value={role.id}>
                  {role.name}
                </option>
              ))}
            </select>
          </label>

          <label className="field">
            <span>检索模式</span>
            <select
              value={mode}
              onChange={(event) => setMode(event.target.value as RetrievalMode)}
            >
              <option value="auto">自动 (auto)</option>
              <option value="lexical">词法检索 (lexical)</option>
              <option value="hybrid">混合检索 (hybrid)</option>
            </select>
          </label>

          <label className="field">
            <span>关键词 / 问题</span>
            <input
              type="search"
              value={query}
              placeholder="例如：拒答正确率、位置偏误、灰度回滚"
              onChange={(event) => setQuery(event.target.value)}
              maxLength={100}
              required
            />
          </label>

          <button
            className="btn btn-primary"
            type="submit"
            disabled={!roleId || !query.trim() || result.status === 'loading'}
          >
            {result.status === 'loading' ? '检索中…' : '检索'}
          </button>
        </form>
      )}

      {result.status === 'loading' && (
        <div className="state-box" role="status">
          <span className="spinner" aria-hidden="true" />
          <span>正在检索资料…</span>
        </div>
      )}

      {result.status === 'error' && (
        <div className="alert alert-danger row-between" role="alert">
          <span>{result.message}</span>
          <button type="button" className="btn btn-secondary btn-sm" onClick={submitSearch}>
            重试检索
          </button>
        </div>
      )}

      {result.status === 'ready' && (
        <div className="search-output">
          <div className="search-summary" role="status">
            <span>
              {result.hits.length
                ? `“${result.query}”返回 ${result.hits.length} 条命中片段`
                : `未找到“${result.query}”的匹配资料`}
            </span>
            <div className="search-meta-pills">
              <StatusBadge status={result.effectiveMode || result.requestedMode} />
              {result.activeBranches !== undefined && (
                <span className="pill-meta">活跃召回分支：{result.activeBranches}</span>
              )}
            </div>
          </div>

          {result.hits.length > 0 && (
            <ul className="knowledge-results">
              {result.hits.map((hit) => (
                <li key={`${hit.chunk_id}-${hit.start_line}`}>
                  <div className="hit-header">
                    <h3>{formatSourceLabel(hit.title)}</h3>
                    {hit.score !== undefined && (
                      <span className="pill-meta">相关度 {hit.score.toFixed(4)}</span>
                    )}
                  </div>
                  <p className="knowledge-heading">{hit.heading || '正文'}</p>
                  <code className="code-inline">
                    {hit.source_path}:{hit.start_line}
                  </code>
                  <details>
                    <summary>查看命中片段</summary>
                    <pre>{hit.text}</pre>
                  </details>
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </section>
  );
}
