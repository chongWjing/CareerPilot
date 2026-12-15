import { FormEvent, useEffect, useState } from 'react';
import { checkHealthReady, loginAdmin } from '../api';
import type { AdminUser, HealthState } from '../types';
import { StatusBadge } from './StatusBadge';

interface LoginViewProps {
  notice?: string | null;
  onSuccess: (user: AdminUser) => void;
}

export function LoginView({ notice, onSuccess }: LoginViewProps) {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [health, setHealth] = useState<HealthState>('loading');

  useEffect(() => {
    const controller = new AbortController();
    void checkHealthReady(controller.signal)
      .then((ok) => {
        if (!controller.signal.aborted) setHealth(ok ? 'healthy' : 'unavailable');
      })
      .catch(() => {
        if (!controller.signal.aborted) setHealth('unavailable');
      });
    return () => controller.abort();
  }, []);

  async function handleSubmit(event: FormEvent) {
    event.preventDefault();
    const trimmedEmail = email.trim();
    if (!trimmedEmail) {
      setError('请输入管理员邮箱');
      return;
    }
    if (!password) {
      setError('请输入密码');
      return;
    }

    setSubmitting(true);
    setError(null);
    try {
      const user = await loginAdmin(trimmedEmail, password);
      onSuccess(user);
    } catch (err) {
      setError(err instanceof Error ? err.message : '登录失败，请检查账号或密码');
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <main className="shell login-shell">
      <header className="topbar-wrap">
        <div className="topbar">
          <div className="brand">
            <img src="/assets/brand-icon.png" alt="CareerPilot" className="brand-mark-img" />
            <span className="brand-copy">
              CareerPilot
              <span className="brand-tag">ADMIN WORKBENCH</span>
            </span>
          </div>
          <StatusBadge status={health} />
        </div>
      </header>

      <section className="login-wrap" aria-labelledby="login-heading">
        <div className="login-split">
          <aside className="login-showcase" aria-label="平台简介">
            <div className="showcase-top">
              <h2 className="showcase-heading">岗位能力训练与评测控制台</h2>
              <p className="showcase-copy">
                面向 AI 产品经理与大模型评测工程师的实训运营中枢，统筹知识入库、题库审核与实战作答复核。
              </p>
            </div>

            <div className="showcase-visual-frame">
              <img
                src="/assets/login-showcase.png"
                alt="CareerPilot 智能训练驾驶舱"
                className="showcase-hero-img"
              />
            </div>
          </aside>

          <article className="panel login-card">
            <div className="login-head">
              <h1 id="login-heading">管理员登录</h1>
              <p className="muted-copy small">
                输入管理员账号以进入题库、知识库与实战复核工作台。
              </p>
            </div>

            {notice && (
              <div className="alert alert-warning" role="status">
                {notice}
              </div>
            )}

            {error && (
              <div className="alert alert-danger" role="alert">
                {error}
              </div>
            )}

            <form className="stack-form" onSubmit={handleSubmit} noValidate>
              <label className="field">
                <span>管理员邮箱</span>
                <input
                  type="email"
                  name="email"
                  autoComplete="username"
                  placeholder="admin@careerpilot.local"
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  disabled={submitting}
                  required
                />
              </label>

              <label className="field">
                <span>密码</span>
                <input
                  type="password"
                  name="password"
                  autoComplete="current-password"
                  placeholder="请输入管理员密码"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  disabled={submitting}
                  required
                />
              </label>

              <button
                type="submit"
                className="btn btn-primary btn-block"
                disabled={submitting}
              >
                {submitting ? '正在验证会话…' : '登录管理台'}
              </button>
            </form>
          </article>
        </div>
      </section>
    </main>
  );
}
