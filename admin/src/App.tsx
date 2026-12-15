import { useCallback, useEffect, useState, type ReactNode } from 'react';
import {
  ApiError,
  fetchAdminMe,
  fetchAdminRoles,
  logoutAdmin,
  setStoredToken,
  setUnauthorizedHandler,
} from './api';
import { EvaluationsTab } from './components/EvaluationsTab';
import {
  CaseReviewIcon,
  EvalIcon,
  KnowledgeIcon,
  LogOutIcon,
  OverviewIcon,
  QuestionsIcon,
  RunsIcon,
} from './components/Icons';
import { KnowledgeTab } from './components/KnowledgeTab';
import { LoginView } from './components/LoginView';
import { OverviewTab } from './components/OverviewTab';
import { QuestionsTab } from './components/QuestionsTab';
import { CaseReviews, hasReviewDraftContent, type CaseReviewDraft } from './components/CaseReviews';
import { RunsTab } from './components/RunsTab';
import type { AdminRoleSummary, AdminUser, TabId } from './types';

const TABS: Array<{ id: TabId; label: string; desc: string; icon: ReactNode }> = [
  { id: 'overview', label: '运行概览', desc: '服务就绪度、待办复核与岗位资产汇总', icon: <OverviewIcon className="nav-icon" /> },
  { id: 'case-reviews', label: '实战作答复核', desc: '按岗位筛选待复核实战作答并完成 Rubric 逐项评分', icon: <CaseReviewIcon className="nav-icon" /> },
  { id: 'questions', label: '题库管理', desc: '单选题与实战案例题库审核维护', icon: <QuestionsIcon className="nav-icon" /> },
  { id: 'knowledge', label: '知识库与检索', desc: '上传岗位材料、切片入库并验证召回原文', icon: <KnowledgeIcon className="nav-icon" /> },
  { id: 'runs', label: '训练运行与复核', desc: '多智能体执行轨迹监控与人工复核处理', icon: <RunsIcon className="nav-icon" /> },
  { id: 'evaluations', label: '实验与评测', desc: '检索对比实验与审核准确率基线评测', icon: <EvalIcon className="nav-icon" /> },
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
  const [caseReviewDrafts, setCaseReviewDrafts] = useState<Record<string, CaseReviewDraft>>({});

  const updateCaseReviewDraft = useCallback((submissionId: string, draft: CaseReviewDraft) => {
    setCaseReviewDrafts((prev) => {
      if (!hasReviewDraftContent(draft)) {
        if (!(submissionId in prev)) return prev;
        const next = { ...prev };
        delete next[submissionId];
        return next;
      }
      return { ...prev, [submissionId]: draft };
    });
  }, []);

  const clearCaseReviewDraft = useCallback((submissionId: string) => {
    setCaseReviewDrafts((prev) => {
      if (!(submissionId in prev)) return prev;
      const next = { ...prev };
      delete next[submissionId];
      return next;
    });
  }, []);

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
        setCaseReviewDrafts({});
        setTabRoleFilter({});
        setActiveTab('overview');
        setAuthStatus('unauthenticated');
        return;
      }
      if (err instanceof ApiError && err.status === 403) {
        setStoredToken(null);
        setCaseReviewDrafts({});
        setTabRoleFilter({});
        setActiveTab('overview');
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
      setCaseReviewDrafts({});
      setTabRoleFilter({});
      setActiveTab('overview');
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
      setCaseReviewDrafts({});
      setTabRoleFilter({});
      setActiveTab('overview');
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
            <img src="/assets/brand-icon.png" alt="CareerPilot" className="brand-mark-img" />
            <span className="brand-copy">
              CareerPilot
              <span className="brand-tag">ADMIN WORKBENCH</span>
            </span>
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

  const activeTabMeta = TABS.find((t) => t.id === activeTab) ?? TABS[0];
  const totalPendingCaseReviews = roles.reduce(
    (sum, item) => sum + (item.pending_case_review_count ?? 0),
    0,
  );
  const totalDraftQuestions = roles.reduce(
    (sum, item) => sum + (item.draft_question_count ?? item.pending_question_count ?? 0),
    0,
  );

  return (
    <div className="workbench-layout">
      <aside className="sidebar" aria-label="管理台导航">
        <div className="sidebar-top-row">
          <div className="sidebar-brand">
            <img src="/assets/brand-icon.png" alt="CareerPilot" className="brand-mark-img" />
            <div className="sidebar-brand-text">
              <span className="brand-name">CareerPilot</span>
              <span className="brand-tag">ADMIN WORKBENCH</span>
            </div>
          </div>

          <details className="mobile-account-menu">
            <summary className="mobile-account-trigger" aria-label="账号与退出菜单">
              <span className="user-dot" aria-hidden="true" />
              <span>账号</span>
            </summary>
            <div className="mobile-account-popover">
              <div className="mobile-account-info">
                <strong className="mobile-account-email">{user.email}</strong>
                <span className="muted-copy small">角色：{user.account_role}</span>
              </div>
              <button
                type="button"
                className="btn btn-secondary btn-sm btn-logout"
                onClick={() => void handleLogout()}
                disabled={signingOut}
              >
                <LogOutIcon className="btn-icon" />
                <span>{signingOut ? '退出中…' : '退出登录'}</span>
              </button>
            </div>
          </details>
        </div>

        <div className="sidebar-section-label">工作模块</div>
        <nav className="sidebar-nav" role="tablist" aria-label="管理台功能模块">
          {TABS.map((tab) => {
            const selected = activeTab === tab.id;
            const navBadgeCount =
              tab.id === 'case-reviews'
                ? totalPendingCaseReviews
                : tab.id === 'questions'
                  ? totalDraftQuestions
                  : 0;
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
                {tab.icon}
                <span className="tab-btn-label">{tab.label}</span>
                {navBadgeCount > 0 && (
                  <span
                    className={`nav-badge ${tab.id === 'case-reviews' ? 'is-warning' : ''}`}
                    aria-label={`${navBadgeCount} 项待处理`}
                  >
                    {navBadgeCount}
                  </span>
                )}
              </button>
            );
          })}
        </nav>

        <div className="sidebar-footer">
          <div className="user-chip" title={`角色：${user.account_role}`}>
            <span className="user-dot" aria-hidden="true" />
            <span className="user-email">{user.email}</span>
          </div>
          <button
            type="button"
            className="btn btn-secondary btn-sm btn-logout"
            onClick={() => void handleLogout()}
            disabled={signingOut}
          >
            <LogOutIcon className="btn-icon" />
            <span>{signingOut ? '退出中…' : '退出登录'}</span>
          </button>
        </div>
      </aside>

      <div className="workbench-main">
        <header className="context-bar">
          <div className="context-title-wrap">
            <span className="context-title">{activeTabMeta.label}</span>
            <span className="context-desc">{activeTabMeta.desc}</span>
          </div>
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

            {activeTab === 'case-reviews' && (
              <CaseReviews
                roles={roles}
                initialRoleFilter={tabRoleFilter['case-reviews']}
                drafts={caseReviewDrafts}
                onUpdateDraft={updateCaseReviewDraft}
                onClearDraft={clearCaseReviewDraft}
                onDataChanged={() => void loadRoles()}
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
    </div>
  );
}
