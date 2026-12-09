import { useCallback, useEffect, useState } from 'react';
import KnowledgeSearch from './KnowledgeSearch';

type State = 'loading' | 'healthy' | 'unavailable';

export default function App() {
  const [state, setState] = useState<State>('loading');
  const [checkedAt, setCheckedAt] = useState<string | null>(null);

  const checkHealth = useCallback(async (signal?: AbortSignal) => {
    setState('loading');
    try {
      const timeout = AbortSignal.timeout(5000);
      const response = await fetch('/api/v1/health/ready', {
        method: 'GET',
        headers: { Accept: 'application/json' },
        signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
      });
      if (!response.ok) throw new Error(`HTTP ${response.status}`);
      const body: unknown = await response.json();
      if (!body || typeof body !== 'object' || !('status' in body) || body.status !== 'ok') {
        throw new Error('Unexpected health response');
      }
      setState('healthy');
    } catch {
      if (signal?.aborted) return;
      setState('unavailable');
    } finally {
      if (!signal?.aborted) setCheckedAt(new Date().toLocaleTimeString('zh-CN', { hour12: false }));
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    void checkHealth(controller.signal);
    return () => controller.abort();
  }, [checkHealth]);

  const label = state === 'healthy' ? '服务正常' : state === 'unavailable' ? '暂不可用' : '检查中';
  return (
    <main className="shell">
      <header className="topbar">
        <div className="brand">CareerPilot<span className="brand-tag">管理台</span></div>
      </header>
      <section className="content">
        <h1>运行概览</h1>
        <article className="health-card">
          <div className="card-heading">
            <div>
              <h2>API 就绪状态</h2>
            </div>
            <span className={`status-pill ${state}`}><i />{label}</span>
          </div>
          <div className="divider" />
          <div className="endpoint-row">
            <div><span className="field-label">检查接口</span><code>GET /api/v1/health/ready</code></div>
            <button className="retry" onClick={() => void checkHealth()} disabled={state === 'loading'}>
              <span className={state === 'loading' ? 'spinner' : 'refresh'}>{state === 'loading' ? '' : '↻'}</span>
              {state === 'loading' ? '检查中' : '重新检查'}
            </button>
          </div>
          {state === 'unavailable' && <p className="error-message" role="status">无法连接或服务尚未就绪，请确认 API 服务后重试。</p>}
          <div className="card-footer"><span>最近检查</span><span>{checkedAt ?? '—'}</span></div>
        </article>
        <KnowledgeSearch />
      </section>
    </main>
  );
}
