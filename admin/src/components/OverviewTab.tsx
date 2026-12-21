import { useCallback, useEffect, useState } from 'react';
import { checkHealthReady } from '../api';
import type { AdminRoleSummary, HealthState, TabId } from '../types';
import { ArrowRightIcon, RefreshIcon } from './Icons';

interface OverviewTabProps {
  roles: AdminRoleSummary[];
  rolesStatus: 'loading' | 'ready' | 'error';
  rolesError: string | null;
  onRetryRoles: () => void;
  onJumpToTab: (tab: TabId, roleId?: string) => void;
}

function getRoleSubtitle(roleId: string): string {
  const lower = roleId.toLowerCase();
  if (lower.includes('eval') || lower.includes('llm')) {
    return '评测集设计、模型幻觉与质量门禁';
  }
  if (lower.includes('app') || lower.includes('开发')) {
    return 'RAG 检索管道、Agent 工具编排、流式接口与可观测性';
  }
  return 'AI 需求拆解、功能架构、指标与风控';
}

export function OverviewTab({
  roles,
  rolesStatus,
  rolesError,
  onRetryRoles,
  onJumpToTab,
}: OverviewTabProps) {
  const [healthState, setHealthState] = useState<HealthState>('loading');

  const checkHealth = useCallback(async (signal?: AbortSignal) => {
    setHealthState('loading');
    try {
      const ok = await checkHealthReady(signal);
      if (signal?.aborted) return;
      setHealthState(ok ? 'healthy' : 'unavailable');
    } catch {
      if (signal?.aborted) return;
      setHealthState('unavailable');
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

  const isReady = rolesStatus === 'ready';
  const hasPendingReviews = isReady && totalPendingCaseReviews > 0;
  const hasDraftQuestions = isReady && totalDraftQuestions > 0;
  const isAllDone = isReady && totalPendingCaseReviews === 0 && totalDraftQuestions === 0;

  const focusHeading =
    rolesStatus === 'loading'
      ? '运行概览'
      : rolesStatus === 'error'
        ? '概览数据暂不可用'
        : hasPendingReviews
          ? `待复核 ${totalPendingCaseReviews} 份`
          : hasDraftQuestions
            ? `待审核题目 ${totalDraftQuestions} 道`
            : '当前待办已全部处理';

  const focusDescription =
    rolesStatus === 'loading'
      ? '正在同步岗位待办与平台资产状态…'
      : rolesStatus === 'error'
        ? '岗位统计加载失败，请重试刷新后再查看待办。'
        : hasPendingReviews
          ? '初评已完成（含规则/AI 初评），进入工作台核对学员作答并提交正式成绩。'
          : hasDraftQuestions
            ? '实战作答均已完成复核，当前题库仍有草稿题待审核发布。'
            : '当前岗位实战作答均已完成复核且无题库草稿，可随时查看复核记录或维护知识库与评测实验。';

  const healthLabel =
    healthState === 'healthy'
      ? rolesStatus === 'error'
        ? '健康检查正常'
        : '服务正常'
      : healthState === 'loading'
        ? '检查中…'
        : '服务异常';

  return (
    <div className="tab-stack">
      <section className="panel overview-focus-panel" aria-labelledby="overview-focus-heading">
        <div className="overview-focus-main">
          <div className="overview-focus-copy">
            <div className="overview-focus-top">
              <h1 id="overview-focus-heading" className="overview-focus-title">
                {focusHeading}
              </h1>
              <div className="health-inline" aria-live="polite">
                <span className={`health-dot is-${healthState}`} aria-hidden="true" />
                <span className="health-inline-label">{healthLabel}</span>
                <button
                  type="button"
                  className="btn-icon-only"
                  onClick={() => void checkHealth()}
                  disabled={healthState === 'loading'}
                  title="重新检查服务状态"
                  aria-label="重新检查服务状态"
                >
                  <RefreshIcon className="btn-icon-xs" />
                </button>
              </div>
            </div>
            <p className="muted-copy small">
              {focusDescription}
            </p>
          </div>

          <div className="overview-focus-actions">
            {hasPendingReviews && (
              <>
                <button
                  type="button"
                  className="btn btn-primary"
                  onClick={() => onJumpToTab('case-reviews', '')}
                >
                  <span>开始复核</span>
                  <ArrowRightIcon className="btn-icon-xs" />
                </button>
                <button
                  type="button"
                  className="btn btn-secondary"
                  onClick={() => onJumpToTab('questions', '')}
                >
                  <span>题库管理{totalDraftQuestions > 0 ? ` · 草稿 ${totalDraftQuestions}` : ''}</span>
                </button>
              </>
            )}
            {!hasPendingReviews && hasDraftQuestions && (
              <>
                <button
                  type="button"
                  className="btn btn-primary"
                  onClick={() => onJumpToTab('questions', '')}
                >
                  <span>题库管理 · 草稿 {totalDraftQuestions}</span>
                  <ArrowRightIcon className="btn-icon-xs" />
                </button>
                <button
                  type="button"
                  className="btn btn-secondary"
                  onClick={() => onJumpToTab('case-reviews', '')}
                >
                  <span>查看复核记录</span>
                </button>
              </>
            )}
            {isAllDone && (
              <>
                <button
                  type="button"
                  className="btn btn-secondary"
                  onClick={() => onJumpToTab('case-reviews', '')}
                >
                  <span>查看复核记录</span>
                </button>
                <button
                  type="button"
                  className="btn btn-ghost"
                  onClick={() => onJumpToTab('questions', '')}
                >
                  <span>题库管理</span>
                </button>
              </>
            )}
            {!isReady && (
              <>
                <button
                  type="button"
                  className="btn btn-secondary"
                  onClick={() => onJumpToTab('case-reviews', '')}
                >
                  <span>实战作答复核</span>
                </button>
                <button
                  type="button"
                  className="btn btn-secondary"
                  onClick={() => onJumpToTab('questions', '')}
                >
                  <span>题库管理</span>
                </button>
              </>
            )}
          </div>
        </div>

        <div className="overview-stats-strip" aria-label="平台资产汇总">
          <div className="overview-stat-cell">
            <span className="overview-stat-label">题库</span>
            <strong className="overview-stat-value">
              {rolesStatus === 'ready' ? totalQuestions : '—'}
            </strong>
            <span className="overview-stat-sub">
              {rolesStatus === 'ready'
                ? `已通过 ${totalApprovedQuestions} · 草稿 ${totalDraftQuestions}`
                : '单选题与实战案例'}
            </span>
          </div>

          <div className="overview-stat-cell">
            <span className="overview-stat-label">文档</span>
            <strong className="overview-stat-value">
              {rolesStatus === 'ready' ? totalDocs : '—'}
            </strong>
            <span className="overview-stat-sub">
              {rolesStatus === 'ready' ? `共 ${totalChunks} 个切片` : '已入库材料'}
            </span>
          </div>

          <div className="overview-stat-cell">
            <span className="overview-stat-label">岗位</span>
            <strong className="overview-stat-value">
              {rolesStatus === 'ready' ? roles.length : '—'}
            </strong>
            <span className="overview-stat-sub">
              {rolesStatus === 'ready' ? `覆盖 ${totalSkills} 项能力` : '岗位能力树'}
            </span>
          </div>
        </div>

        {rolesStatus === 'ready' && (
          <details className="overview-secondary-details">
            <summary>查看资产明细</summary>
            <p className="muted-copy small">
              题库：已通过 {totalApprovedQuestions} · 草稿 {totalDraftQuestions} · 知识切片：{totalChunks} · 能力项：{totalSkills}
            </p>
          </details>
        )}
      </section>

      {healthState === 'unavailable' && (
        <div className="alert alert-danger row-between wrap" role="alert">
          <span>后端服务或 PostgreSQL 数据库尚未就绪（GET /api/v1/health/ready 检查异常），请确认容器或本机服务状态后重试。</span>
          <button
            type="button"
            className="btn btn-secondary btn-sm"
            onClick={() => void checkHealth()}
          >
            立即重试
          </button>
        </div>
      )}

      <section className="panel" aria-labelledby="roles-overview-heading">
        <div className="panel-header roles-overview-header">
          <div className="roles-overview-title-group">
            <h2 id="roles-overview-heading">岗位配置与待办</h2>
            <p className="muted-copy small">
              按岗位查看能力项、知识切片、题库审核与待复核作答数
            </p>
          </div>
          <button
            type="button"
            className="btn btn-secondary btn-sm roles-refresh-btn"
            onClick={onRetryRoles}
            disabled={rolesStatus === 'loading'}
          >
            {rolesStatus === 'loading' ? (
              <span className="spinner" aria-hidden="true" />
            ) : (
              <RefreshIcon className="btn-icon-xs" />
            )}
            <span>{rolesStatus === 'loading' ? '加载中…' : '刷新'}</span>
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
          <div className="state-box state-box-illustrated" role="status">
            <img src="/assets/empty-state.png" alt="" aria-hidden="true" className="empty-state-art" />
            <span>暂无岗位目录数据，请先执行岗位种子初始化脚本。</span>
          </div>
        )}

        {roles.length > 0 && (
          <ul className="role-compact-list" aria-label="岗位待办与资产列表">
            {roles.map((role) => {
              const pendingReviews = role.pending_case_review_count ?? 0;
              const approvedQuestions = role.approved_question_count ?? 0;
              const draftQuestions =
                role.draft_question_count ?? role.pending_question_count ?? 0;

              return (
                <li key={role.id} className="role-compact-row">
                  <div className="role-compact-info">
                    <div className="role-compact-title-line">
                      <h3>{role.name}</h3>
                      <span className={`role-pending-pill ${pendingReviews > 0 ? 'is-pending' : ''}`}>
                        {pendingReviews > 0 ? `待复核 ${pendingReviews}` : '待复核 0'}
                      </span>
                    </div>
                    <p className="muted-copy small role-compact-subtitle">{getRoleSubtitle(role.id)}</p>
                    <details className="role-meta-details">
                      <summary>详情</summary>
                      <div className="role-meta-body">
                        <span className="role-compact-id">ID：{role.id}</span>
                        <span>
                          能力 {role.skill_count} · 文档 {role.document_count}
                          {role.chunk_count !== undefined ? `（${role.chunk_count} 片）` : ''} · 题库 {role.question_count}（过 {approvedQuestions} / 草 {draftQuestions}）
                        </span>
                      </div>
                    </details>
                  </div>

                  <div className="role-compact-metrics">
                    <div className="role-compact-stat">
                      <strong>{role.skill_count}</strong>
                      <span>能力项</span>
                    </div>
                    <div className="role-compact-stat">
                      <strong>{role.document_count}</strong>
                      <span>
                        文档{role.chunk_count !== undefined ? ` / ${role.chunk_count}片` : ''}
                      </span>
                    </div>
                    <div className="role-compact-stat">
                      <strong>{role.question_count}</strong>
                      <span>过{approvedQuestions} / 草{draftQuestions}</span>
                    </div>
                    <div className={`role-compact-stat ${pendingReviews > 0 ? 'is-pending' : ''}`}>
                      <strong>{pendingReviews}</strong>
                      <span>待复核</span>
                    </div>
                  </div>

                  <div className="role-compact-actions">
                    <button
                      type="button"
                      className={`btn btn-sm ${pendingReviews > 0 ? 'btn-primary' : 'btn-secondary'}`}
                      onClick={() => onJumpToTab('case-reviews', role.id)}
                    >
                      <span>复核{pendingReviews > 0 ? ` (${pendingReviews})` : ''}</span>
                    </button>
                    <button
                      type="button"
                      className="btn btn-secondary btn-sm"
                      onClick={() => onJumpToTab('questions', role.id)}
                    >
                      题库
                    </button>
                    <button
                      type="button"
                      className="btn btn-ghost btn-sm"
                      onClick={() => onJumpToTab('knowledge', role.id)}
                    >
                      知识库
                    </button>
                    <button
                      type="button"
                      className="btn btn-ghost btn-sm"
                      onClick={() => onJumpToTab('runs', role.id)}
                    >
                      运行
                    </button>
                  </div>
                </li>
              );
            })}
          </ul>
        )}
      </section>
    </div>
  );
}
