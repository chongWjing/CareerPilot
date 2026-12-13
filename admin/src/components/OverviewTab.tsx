import { useCallback, useEffect, useState } from 'react';
import { checkHealthReady } from '../api';
import type { AdminRoleSummary, HealthState, TabId } from '../types';
import {
  ArrowRightIcon,
  CaseReviewIcon,
  EvalIcon,
  KnowledgeIcon,
  QuestionsIcon,
  RefreshIcon,
} from './Icons';
import { StatusBadge } from './StatusBadge';

interface OverviewTabProps {
  roles: AdminRoleSummary[];
  rolesStatus: 'loading' | 'ready' | 'error';
  rolesError: string | null;
  onRetryRoles: () => void;
  onJumpToTab: (tab: TabId, roleId?: string) => void;
}

function getRoleCoverAsset(roleId: string): { src: string; subtitle: string } {
  const lower = roleId.toLowerCase();
  if (lower.includes('eval') || lower.includes('llm')) {
    return {
      src: '/assets/role-llmeval.png',
      subtitle: '评测集设计、模型幻觉/拒答测试与质量门禁',
    };
  }
  return {
    src: '/assets/role-aipm.png',
    subtitle: 'AI 需求拆解、功能架构设计、指标体系与上线风控',
  };
}

export function OverviewTab({
  roles,
  rolesStatus,
  rolesError,
  onRetryRoles,
  onJumpToTab,
}: OverviewTabProps) {
  const [healthState, setHealthState] = useState<HealthState>('loading');
  const [checkedAt, setCheckedAt] = useState<string | null>(null);

  const checkHealth = useCallback(async (signal?: AbortSignal) => {
    setHealthState('loading');
    try {
      const ok = await checkHealthReady(signal);
      if (signal?.aborted) return;
      setHealthState(ok ? 'healthy' : 'unavailable');
    } catch {
      if (signal?.aborted) return;
      setHealthState('unavailable');
    } finally {
      if (!signal?.aborted) {
        setCheckedAt(new Date().toLocaleTimeString('zh-CN', { hour12: false }));
      }
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    void checkHealth(controller.signal);
    return () => controller.abort();
  }, [checkHealth]);

  const totalSkills = roles.reduce((sum, item) => sum + item.skill_count, 0);
  const totalDocs = roles.reduce((sum, item) => sum + item.document_count, 0);
  const totalChunks = roles.reduce((sum, item) => sum + (item.chunk_count ?? 0), 0);
  const totalQuestions = roles.reduce((sum, item) => sum + item.question_count, 0);
  const totalApprovedQuestions = roles.reduce(
    (sum, item) => sum + (item.approved_question_count ?? 0),
    0,
  );
  const totalDraftQuestions = roles.reduce(
    (sum, item) => sum + (item.draft_question_count ?? item.pending_question_count ?? 0),
    0,
  );
  const totalPendingCaseReviews = roles.reduce(
    (sum, item) => sum + (item.pending_case_review_count ?? 0),
    0,
  );

  return (
    <div className="tab-stack">
      <section className="overview-hero" aria-labelledby="overview-hero-heading">
        <img
          src="/assets/hero-briefing.png"
          alt=""
          aria-hidden="true"
          className="overview-hero-bg"
        />
        <div className="overview-hero-scrim" aria-hidden="true" />

        <div className="overview-hero-inner">
          <div className="overview-hero-copy">
            <span className="overview-hero-eyebrow">CAREERPILOT EXECUTIVE BRIEFING</span>
            <h1 id="overview-hero-heading">运行概览</h1>
            <p>
              实时监测后端服务与数据库就绪状态，统筹管理岗位待复核实战作答、题库审核与知识切片检索。
            </p>
            <div className="overview-hero-actions">
              <button
                type="button"
                className="btn btn-primary btn-sm"
                onClick={() => onJumpToTab('case-reviews', '')}
              >
                <span>
                  处理待复核作答{totalPendingCaseReviews > 0 ? ` (${totalPendingCaseReviews})` : ''}
                </span>
                <ArrowRightIcon className="btn-icon-xs" />
              </button>
              <button
                type="button"
                className="btn btn-hero-ghost btn-sm"
                onClick={() => onJumpToTab('questions', '')}
              >
                <span>题库管理{totalDraftQuestions > 0 ? ` · 草稿 ${totalDraftQuestions}` : ''}</span>
              </button>
              <button
                type="button"
                className="btn btn-hero-ghost btn-sm"
                onClick={() => onJumpToTab('knowledge', '')}
              >
                <span>知识库与检索</span>
              </button>
              <button
                type="button"
                className="btn btn-hero-ghost btn-sm"
                onClick={() => onJumpToTab('evaluations')}
              >
                <span>实验与评测</span>
              </button>
            </div>
          </div>

          <div className="overview-hero-status">
            <div className="overview-hero-status-top">
              <span className="overview-hero-status-label">API 与数据库健康</span>
              <StatusBadge status={healthState} />
            </div>
            <code className="hero-endpoint-code">GET /api/v1/health/ready</code>
            <div className="overview-hero-status-foot">
              <span className="overview-hero-status-meta">最近检查：{checkedAt ?? '—'}</span>
              <button
                type="button"
                className="btn btn-hero-ghost btn-sm"
                onClick={() => void checkHealth()}
                disabled={healthState === 'loading'}
              >
                {healthState === 'loading' ? (
                  <span className="spinner" aria-hidden="true" />
                ) : (
                  <RefreshIcon className="btn-icon-xs" />
                )}
                <span>{healthState === 'loading' ? '检查中…' : '重新检查'}</span>
              </button>
            </div>
          </div>
        </div>
      </section>

      {healthState === 'unavailable' && (
        <div className="alert alert-danger row-between wrap" role="alert">
          <span>无法连接或数据库尚未就绪，请确认后端服务及 PostgreSQL 后重试。</span>
          <button
            type="button"
            className="btn btn-secondary btn-sm"
            onClick={() => void checkHealth()}
          >
            立即重试
          </button>
        </div>
      )}

      <section className="kpi-grid" aria-label="核心待办与资产汇总">
        <article
          className={`kpi-card ${totalPendingCaseReviews > 0 ? 'kpi-card-highlight' : ''}`}
        >
          <div className="kpi-top">
            <span className="kpi-label">待复核作答</span>
            <span
              className={`kpi-icon ${totalPendingCaseReviews > 0 ? 'kpi-icon-warning' : 'kpi-icon-primary'}`}
            >
              <CaseReviewIcon />
            </span>
          </div>
          <strong className="kpi-value">
            {rolesStatus === 'ready' ? totalPendingCaseReviews : '—'}
          </strong>
          <div className="row-between">
            <span className="kpi-sub">规则初评待人工复核</span>
            <button
              type="button"
              className="btn btn-ghost btn-sm kpi-jump-btn"
              onClick={() => onJumpToTab('case-reviews', '')}
            >
              去处理
            </button>
          </div>
        </article>

        <article className="kpi-card">
          <div className="kpi-top">
            <span className="kpi-label">题库规模</span>
            <span className="kpi-icon kpi-icon-accent">
              <QuestionsIcon />
            </span>
          </div>
          <strong className="kpi-value">{rolesStatus === 'ready' ? totalQuestions : '—'}</strong>
          <span className="kpi-sub">
            {rolesStatus === 'ready'
              ? `已通过 ${totalApprovedQuestions} · 草稿 ${totalDraftQuestions}`
              : '单选题与岗位实战案例'}
          </span>
        </article>

        <article className="kpi-card">
          <div className="kpi-top">
            <span className="kpi-label">知识文档数</span>
            <span className="kpi-icon kpi-icon-success">
              <KnowledgeIcon />
            </span>
          </div>
          <strong className="kpi-value">{rolesStatus === 'ready' ? totalDocs : '—'}</strong>
          <span className="kpi-sub">
            {rolesStatus === 'ready' ? `共 ${totalChunks} 个知识切片` : '已入库文档与版本'}
          </span>
        </article>

        <article className="kpi-card">
          <div className="kpi-top">
            <span className="kpi-label">配置岗位</span>
            <span className="kpi-icon kpi-icon-primary">
              <EvalIcon />
            </span>
          </div>
          <strong className="kpi-value">{rolesStatus === 'ready' ? roles.length : '—'}</strong>
          <span className="kpi-sub">
            {rolesStatus === 'ready' ? `覆盖 ${totalSkills} 项岗位能力` : '岗位技能树节点'}
          </span>
        </article>
      </section>

      <section className="panel" aria-labelledby="roles-overview-heading">
        <div className="panel-header wrap">
          <div>
            <h2 id="roles-overview-heading">岗位配置与待办分布</h2>
            <p className="muted-copy small">
              按岗位汇总能力树、知识切片、草稿/通过题库及待复核作答数，支持直接跳转过滤处理
            </p>
          </div>
          <button
            type="button"
            className="btn btn-secondary btn-sm"
            onClick={onRetryRoles}
            disabled={rolesStatus === 'loading'}
          >
            {rolesStatus === 'loading' ? (
              <span className="spinner" aria-hidden="true" />
            ) : (
              <RefreshIcon className="btn-icon-xs" />
            )}
            <span>{rolesStatus === 'loading' ? '加载中…' : '刷新岗位统计'}</span>
          </button>
        </div>

        {rolesStatus === 'loading' && roles.length === 0 && (
          <div className="state-box" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>正在加载岗位统计数据…</span>
          </div>
        )}

        {rolesStatus === 'error' && (
          <div className="alert alert-danger row-between wrap" role="alert">
            <span>{rolesError ?? '岗位统计加载失败，请重试。'}</span>
            <button type="button" className="btn btn-secondary btn-sm" onClick={onRetryRoles}>
              重试
            </button>
          </div>
        )}

        {rolesStatus === 'ready' && roles.length === 0 && (
          <div className="state-box" role="status">
            <span>暂无岗位目录数据，请先执行岗位种子初始化脚本。</span>
          </div>
        )}

        {roles.length > 0 && (
          <div className="role-visual-grid" aria-label="岗位工作台快捷卡片">
            {roles.map((role) => {
              const cover = getRoleCoverAsset(role.id);
              const pendingReviews = role.pending_case_review_count ?? 0;
              const approvedQuestions = role.approved_question_count ?? 0;
              const draftQuestions =
                role.draft_question_count ?? role.pending_question_count ?? 0;

              return (
                <article key={role.id} className="role-visual-card">
                  <div className="role-visual-cover">
                    <img src={cover.src} alt={`${role.name} 岗位视觉封面`} />
                    <div className="role-visual-cover-scrim" aria-hidden="true" />
                    <span className="role-visual-id-pill">{role.id}</span>
                    {pendingReviews > 0 && (
                      <span className="role-visual-pending-pill">
                        待复核 {pendingReviews}
                      </span>
                    )}
                  </div>
                  <div className="role-visual-body">
                    <div>
                      <h3>{role.name}</h3>
                      <p className="muted-copy small">{cover.subtitle}</p>
                    </div>

                    <div className="role-visual-metrics role-visual-metrics-4">
                      <div className="role-visual-stat">
                        <strong>{role.skill_count}</strong>
                        <span>能力项</span>
                      </div>
                      <div className="role-visual-stat">
                        <strong>{role.document_count}</strong>
                        <span>
                          文档
                          {role.chunk_count !== undefined ? ` · ${role.chunk_count}片` : ''}
                        </span>
                      </div>
                      <div className="role-visual-stat">
                        <strong>{role.question_count}</strong>
                        <span>过{approvedQuestions} / 草{draftQuestions}</span>
                      </div>
                      <div
                        className={`role-visual-stat ${pendingReviews > 0 ? 'is-pending' : ''}`}
                      >
                        <strong>{pendingReviews}</strong>
                        <span>待复核</span>
                      </div>
                    </div>

                    <div className="action-row">
                      <button
                        type="button"
                        className={`btn btn-sm ${pendingReviews > 0 ? 'btn-primary' : 'btn-secondary'}`}
                        onClick={() => onJumpToTab('case-reviews', role.id)}
                      >
                        <span>复核作答{pendingReviews > 0 ? ` (${pendingReviews})` : ''}</span>
                        <ArrowRightIcon className="btn-icon-xs" />
                      </button>
                      <button
                        type="button"
                        className="btn btn-secondary btn-sm"
                        onClick={() => onJumpToTab('questions', role.id)}
                      >
                        <span>管理题库</span>
                        <ArrowRightIcon className="btn-icon-xs" />
                      </button>
                      <button
                        type="button"
                        className="btn btn-ghost btn-sm"
                        onClick={() => onJumpToTab('knowledge', role.id)}
                      >
                        <span>知识库</span>
                      </button>
                      <button
                        type="button"
                        className="btn btn-ghost btn-sm"
                        onClick={() => onJumpToTab('runs', role.id)}
                      >
                        <span>运行轨迹</span>
                      </button>
                    </div>
                  </div>
                </article>
              );
            })}
          </div>
        )}
      </section>
    </div>
  );
}
