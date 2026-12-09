import { useEffect, useState } from 'react';
import { formatSourceLabel } from './ragSource';

type Role = { id: string; name: string };
type Hit = {
  chunk_id: number;
  source_path: string;
  title: string;
  heading: string;
  start_line: number;
  text: string;
};

type Roles =
  | { status: 'loading' | 'error' }
  | { status: 'ready'; items: Role[] };

type SearchResult =
  | { status: 'idle' | 'loading' | 'error' }
  | { status: 'ready'; hits: Hit[]; query: string };

async function readApi<T>(url: string, signal: AbortSignal): Promise<T> {
  const response = await fetch(url, {
    headers: { Accept: 'application/json' },
    signal: AbortSignal.any([signal, AbortSignal.timeout(8000)]),
  });
  if (!response.ok) throw new Error(`HTTP ${response.status}`);
  return response.json();
}

export default function KnowledgeSearch() {
  const [roles, setRoles] = useState<Roles>({ status: 'loading' });
  const [rolesAttempt, setRolesAttempt] = useState(0);
  const [roleId, setRoleId] = useState('');
  const [query, setQuery] = useState('');
  const [request, setRequest] = useState<{ roleId: string; query: string } | null>(null);
  const [result, setResult] = useState<SearchResult>({ status: 'idle' });

  useEffect(() => {
    const controller = new AbortController();
    setRoles({ status: 'loading' });
    void readApi<Role[]>('/api/v1/roles', controller.signal).then((items) => {
      if (controller.signal.aborted) return;
      setRoles({ status: 'ready', items });
      setRoleId(items[0]?.id ?? '');
    }).catch(() => {
      if (!controller.signal.aborted) setRoles({ status: 'error' });
    });
    return () => controller.abort();
  }, [rolesAttempt]);

  useEffect(() => {
    if (!request) return;
    const controller = new AbortController();
    const params = new URLSearchParams({ q: request.query, limit: '10' });
    void readApi<Hit[]>(`/api/v1/roles/${encodeURIComponent(request.roleId)}/knowledge/search?${params}`, controller.signal)
      .then((hits) => {
        if (!controller.signal.aborted) setResult({ status: 'ready', hits, query: request.query });
      }).catch(() => {
        if (!controller.signal.aborted) setResult({ status: 'error' });
      });
    return () => controller.abort();
  }, [request]);

  return (
    <section className="knowledge-search" aria-labelledby="knowledge-heading">
      <h2 id="knowledge-heading">岗位资料检索</h2>
      {roles.status === 'loading' && <p role="status">正在加载岗位…</p>}
      {roles.status === 'error' && (
        <div className="knowledge-retry">
          <p role="status">岗位列表加载失败。</p>
          <button className="retry" type="button" onClick={() => setRolesAttempt((value) => value + 1)}>重新加载</button>
        </div>
      )}
      {roles.status === 'ready' && roles.items.length === 0 && <p role="status">还没有可检索的岗位。</p>}
      {roles.status === 'ready' && roles.items.length > 0 && (
        <form className="knowledge-form" onSubmit={(event) => {
          event.preventDefault();
          const term = query.trim();
          if (!roleId || !term) return;
          setResult({ status: 'loading' });
          setRequest({ roleId, query: term });
        }}>
          <label>
            岗位
            <select value={roleId} onChange={(event) => {
              setRoleId(event.target.value);
              setRequest(null);
              setResult({ status: 'idle' });
            }}>
              {roles.items.map((role) => <option key={role.id} value={role.id}>{role.name}</option>)}
            </select>
          </label>
          <label>
            关键词
            <input type="search" value={query} onChange={(event) => setQuery(event.target.value)} maxLength={100} required />
          </label>
          <button className="retry" type="submit" disabled={!roleId || !query.trim() || result.status === 'loading'}>检索</button>
        </form>
      )}
      {result.status === 'loading' && <p role="status">正在检索资料…</p>}
      {result.status === 'error' && <p role="status">检索失败，请重试。</p>}
      {result.status === 'ready' && (
        <div>
          <p role="status">{result.hits.length ? `“${result.query}”返回 ${result.hits.length} 条结果。` : `未找到“${result.query}”的匹配资料。`}</p>
          <ul className="knowledge-results">
            {result.hits.map((hit) => (
              <li key={hit.chunk_id}>
                <h3>{formatSourceLabel(hit.title)}</h3>
                <p className="knowledge-heading">{hit.heading || '正文'}</p>
                <code>{hit.source_path}:{hit.start_line}</code>
                <details><summary>查看命中片段</summary><pre>{hit.text}</pre></details>
              </li>
            ))}
          </ul>
        </div>
      )}
    </section>
  );
}
