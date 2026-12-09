import { useCallback, useEffect, useState } from 'react';
import {
  ApiError,
  fetchAdminMe,
  fetchAdminRoles,
  logoutAdmin,
  setStoredToken,
  setUnauthorizedHandler,
} from './api';
import { EvaluationsTab } from './components/EvaluationsTab';
import { KnowledgeTab } from './components/KnowledgeTab';
import { LoginView } from './components/LoginView';
import { OverviewTab } from './components/OverviewTab';
import { QuestionsTab } from './components/QuestionsTab';
import { RunsTab } from './components/RunsTab';
import type { AdminRoleSummary, AdminUser, TabId } from './types';

const TABS: Array<{ id: TabId; label: string }> = [
  { id: 'overview', label: '运行概览' },
  { id: 'knowledge', label: '知识库与检索' },
  { id: 'questions', label: '题库与实战案例' },
  { id: 'runs', label: '训练运行与复核' },
  { id: 'evaluations', label: '实验与评测' },
];

export default function App() {
  const [authStatus, setAuthStatus] = useState<'checking' | 'unauthenticated' | 'authenticated'>(
    'checking',
  );
  const [user, setUser] = useState<AdminUser | null>(null);
  const [authNotice, setAuthNotice] = useState<string | null>(null);
  const [authCheckError, setAuthCheckError] = useState<string | null>(null);
  const [signingOut, setSigningOut] = useState(false);

  const [activeTab, setActiveTab] = useState<TabId>('overview');
  const [tabRoleFilter, setTabRoleFilter] = useState<Partial<Record<TabId, string>>>({});

  const [roles, setRoles] = useState<AdminRoleSummary[]>([]);
  const [rolesStatus, setRolesStatus] = useState<'loading' | 'ready' | 'error'>('loading');
  const [rolesError, setRolesError] = useState<string | null>(null);

  const verifySession = useCallback(async (signal?: AbortSignal) => {
    setAuthStatus('checking');
    setAuthCheckError(null);
    try {
      const me = await fetchAdminMe(signal);
      if (signal?.aborted) return;
      setUser(me);
      setAuthNotice(null);
      setAuthStatus('authenticated');
    } catch (err) {
      if (signal?.aborted) return;
      setUser(null);
      if (err instanceof ApiError && err.status === 401) {
        setStoredToken(null);
        setAuthStatus('unauthenticated');
        return;
      }
      if (err instanceof ApiError && err.status === 403) {
        setStoredToken(null);
        setAuthCheckError('当前账号无管理员权限，请使用管理员账号登录。');
        setAuthStatus('unauthenticated');
        return;
      }
      setAuthCheckError(err instanceof Error ? err.message : '无法校验登录状态');
      setAuthStatus('unauthenticated');
    }
  }, []);

  useEffect(() => {
    setUnauthorizedHandler(() => {
      setUser(null);
      setAuthNotice('登录会话已过期或失效，请重新登录。');
      setAuthStatus('unauthenticated');
    });
    return () => setUnauthorizedHandler(null);
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    void verifySession(controller.signal);
    return () => controller.abort();
  }, [verifySession]);

  const loadRoles = useCallback(async (signal?: AbortSignal) => {
    setRolesStatus('loading');
    setRolesError(null);
    try {
      const items = await fetchAdminRoles(signal);
      if (signal?.aborted) return;
      setRoles(items);
      setRolesStatus('ready');
    } catch (err) {
      if (signal?.aborted) return;
      setRolesError(err instanceof Error ? err.message : '岗位数据加载失败');
      setRolesStatus('error');
    }
  }, []);

  useEffect(() => {
    if (authStatus !== 'authenticated') return;
    const controller = new AbortController();
    void loadRoles(controller.signal);
    return () => controller.abort();
  }, [authStatus, loadRoles]);

  async function handleLogout() {
    setSigningOut(true);
    try {
      await logoutAdmin();
    } catch {
      // Clear local session view even if server session was already gone.
    } finally {
      setSigningOut(false);
      setUser(null);
      setRoles([]);
      setAuthNotice('您已安全退出管理台。');
      setAuthStatus('unauthenticated');
    }
  }

  function handleJumpToTab(tab: TabId, roleId?: string) {
    if (roleId !== undefined) {
      setTabRoleFilter((prev) => ({ ...prev, [tab]: roleId }));
    }
    setActiveTab(tab);
  }

  if (authStatus === 'checking') {
    return (
      <main className="shell login-shell">
        <header className="topbar">
          <div className="brand">
            CareerPilot<span className="brand-tag">管理与审核工作台</span>
          </div>
        </header>
        <section className="login-wrap">
          <div className="panel state-box" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>正在检查管理员会话…</span>
          </div>
        </section>
      </main>
    );
  }

  if (authStatus === 'unauthenticated' || !user) {
    return (
      <LoginView
        notice={authNotice ?? authCheckError}
        onSuccess={(loggedInUser) => {
          setUser(loggedInUser);
          setAuthNotice(null);
          setAuthCheckError(null);
          setAuthStatus('authenticated');
        }}
      />
    );
  }

  return (
    <div className="shell">
      <header className="topbar-wrap">
        <div className="topbar">
          <div className="brand">
            CareerPilot<span className="brand-tag">管理与审核工作台</span>
          </div>

          <div className="topbar-right">
            <div className="user-chip" title={`角色：${user.account_role}`}>
              <span className="user-dot" aria-hidden="true" />
              <span>{user.email}</span>
            </div>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={() => void handleLogout()}
              disabled={signingOut}
            >
              {signingOut ? '退出中…' : '退出登录'}
            </button>
          </div>
        </div>

        <nav className="tab-nav" aria-label="管理台功能模块">
          <div className="tab-list" role="tablist">
            {TABS.map((tab) => {
              const selected = activeTab === tab.id;
              return (
                <button
                  key={tab.id}
                  id={`tab-${tab.id}`}
                  role="tab"
                  type="button"
                  aria-selected={selected}
                  aria-controls={`panel-${tab.id}`}
                  className={`tab-btn ${selected ? 'is-active' : ''}`}
                  onClick={() => setActiveTab(tab.id)}
                >
                  {tab.label}
                </button>
              );
            })}
          </div>
        </nav>
      </header>

      <main className="content">
        {activeTab !== 'overview' && rolesStatus === 'error' && (
          <div className="alert alert-warning row-between" role="status">
            <span>{rolesError ?? '岗位目录加载失败，筛选与新建下拉可能为空。'}</span>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={() => void loadRoles()}
            >
              重试加载岗位
            </button>
          </div>
        )}
        <section
          id={`panel-${activeTab}`}
          role="tabpanel"
          aria-labelledby={`tab-${activeTab}`}
        >
          {activeTab === 'overview' && (
            <OverviewTab
              roles={roles}
              rolesStatus={rolesStatus}
              rolesError={rolesError}
              onRetryRoles={() => void loadRoles()}
              onJumpToTab={handleJumpToTab}
            />
          )}

          {activeTab === 'knowledge' && (
            <KnowledgeTab
              roles={roles}
              initialRoleFilter={tabRoleFilter.knowledge}
              onDataChanged={() => void loadRoles()}
            />
          )}

          {activeTab === 'questions' && (
            <QuestionsTab
              roles={roles}
              initialRoleFilter={tabRoleFilter.questions}
              onDataChanged={() => void loadRoles()}
            />
          )}

          {activeTab === 'runs' && (
            <RunsTab roles={roles} initialRoleFilter={tabRoleFilter.runs} />
          )}

          {activeTab === 'evaluations' && <EvaluationsTab />}
        </section>
      </main>
    </div>
  );
}
