import { FormEvent, useEffect, useState } from 'react';
import { checkHealthReady, loginAdmin } from '../api';
import type { AdminUser, HealthState } from '../types';
import { BrandLogo } from './Icons';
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
            <span className="brand-mark">
              <BrandLogo className="brand-svg" />
            </span>
            <span className="brand-copy">
              CareerPilot
              <span className="brand-tag">ADMIN WORKBENCH</span>
            </span>
          </div>
          <StatusBadge status={health} />
        </div>
      </header>

      <section className="login-wrap" aria-labelledby="login-heading">
        <article className="panel login-card">
          <div className="login-head">
            <span className="eyebrow">ADMIN ACCESS</span>
            <h1 id="login-heading">管理员登录</h1>
            <p className="muted-copy">
              登录后可管理岗位知识库、审核题目与实战案例、监控多智能体运行轨迹并查看基准评测结果。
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

          <div className="login-foot">
            <span>会话方式：HttpOnly Cookie + Bearer 兼容</span>
            <code>POST /api/v1/admin/auth/login</code>
          </div>
        </article>
      </section>
    </main>
  );
}
