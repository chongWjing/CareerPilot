import { useCallback, useEffect, useState } from 'react';
import { checkHealthReady } from '../api';
import type { AdminRoleSummary, HealthState, TabId } from '../types';
import {
  ArrowRightIcon,
  CheckCircleIcon,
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
  const totalQuestions = roles.reduce((sum, item) => sum + item.question_count, 0);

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
              实时监测后端服务与数据库就绪状态，统筹管理岗位技能树、知识切片向量化、题库与实战复核流水线。
            </p>
            <div className="overview-hero-actions">
              <button
                type="button"
                className="btn btn-primary btn-sm"
                onClick={() => onJumpToTab('questions')}
              >
                <span>审核题库与实战</span>
                <ArrowRightIcon className="btn-icon-xs" />
              </button>
              <button
                type="button"
                className="btn btn-hero-ghost btn-sm"
                onClick={() => onJumpToTab('knowledge')}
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
            <span className="overview-hero-status-label">系统健康探针</span>
            <StatusBadge status={healthState} />
            <span className="overview-hero-status-meta">最近检查：{checkedAt ?? '—'}</span>
          </div>
        </div>
      </section>

      <article className="panel health-card">
        <div className="card-heading">
          <div>
            <h2>API 就绪状态</h2>
            <p className="muted-copy small">实时探测后端进程与 PostgreSQL 数据库连通性</p>
          </div>
          <StatusBadge status={healthState} />
        </div>
        <div className="divider" />
        <div className="endpoint-row">
          <div>
            <span className="field-label">检查接口</span>
            <code>GET /api/v1/health/ready</code>
          </div>
          <button
            type="button"
            className="btn btn-secondary"
            onClick={() => void checkHealth()}
            disabled={healthState === 'loading'}
          >
            {healthState === 'loading' ? (
              <span className="spinner" aria-hidden="true" />
            ) : (
              <RefreshIcon className="btn-icon" />
            )}
            <span>{healthState === 'loading' ? '检查中…' : '重新检查'}</span>
          </button>
        </div>
        {healthState === 'unavailable' && (
          <p className="alert alert-danger" role="status">
            无法连接或数据库尚未就绪，请确认后端服务及 PostgreSQL 后重试。
          </p>
        )}
        <div className="card-footer">
          <span>最近检查</span>
          <span>{checkedAt ?? '—'}</span>
        </div>
      </article>

      <section className="kpi-grid" aria-label="内容资产汇总">
        <article className="kpi-card">
          <div className="kpi-top">
            <span className="kpi-label">配置岗位</span>
            <span className="kpi-icon kpi-icon-primary">
              <CheckCircleIcon />
            </span>
          </div>
          <strong className="kpi-value">{rolesStatus === 'ready' ? roles.length : '—'}</strong>
          <span className="kpi-sub">GET /api/v1/admin/roles</span>
        </article>
        <article className="kpi-card">
          <div className="kpi-top">
            <span className="kpi-label">能力项总数</span>
            <span className="kpi-icon kpi-icon-accent">
              <EvalIcon />
            </span>
          </div>
          <strong className="kpi-value">{rolesStatus === 'ready' ? totalSkills : '—'}</strong>
          <span className="kpi-sub">覆盖岗位技能树节点</span>
        </article>
        <article className="kpi-card">
          <div className="kpi-top">
            <span className="kpi-label">知识文档数</span>
            <span className="kpi-icon kpi-icon-success">
              <KnowledgeIcon />
            </span>
          </div>
          <strong className="kpi-value">{rolesStatus === 'ready' ? totalDocs : '—'}</strong>
          <span className="kpi-sub">已入库文档与版本</span>
        </article>
        <article className="kpi-card">
          <div className="kpi-top">
            <span className="kpi-label">题库总数</span>
            <span className="kpi-icon kpi-icon-warning">
              <QuestionsIcon />
            </span>
          </div>
          <strong className="kpi-value">{rolesStatus === 'ready' ? totalQuestions : '—'}</strong>
          <span className="kpi-sub">单选题与岗位实战案例</span>
        </article>
      </section>

      {roles.length > 0 && (
        <section className="role-visual-grid" aria-label="岗位工作台快捷卡片">
          {roles.map((role) => {
            const cover = getRoleCoverAsset(role.id);
            return (
              <article key={role.id} className="role-visual-card">
                <div className="role-visual-cover">
                  <img src={cover.src} alt={`${role.name} 岗位视觉封面`} />
                  <div className="role-visual-cover-scrim" aria-hidden="true" />
                  <span className="role-visual-id-pill">{role.id}</span>
                </div>
                <div className="role-visual-body">
                  <div>
                    <h3>{role.name}</h3>
                    <p className="muted-copy small">{cover.subtitle}</p>
                  </div>

                  <div className="role-visual-metrics">
                    <div className="role-visual-stat">
                      <strong>{role.skill_count}</strong>
                      <span>能力项</span>
                    </div>
                    <div className="role-visual-stat">
                      <strong>{role.document_count}</strong>
                      <span>知识文档</span>
                    </div>
                    <div className="role-visual-stat">
                      <strong>{role.question_count}</strong>
                      <span>题库规模</span>
                    </div>
                  </div>

                  <div className="action-row">
                    <button
                      type="button"
                      className="btn btn-secondary btn-sm"
                      onClick={() => onJumpToTab('knowledge', role.id)}
                    >
                      <span>管理知识库</span>
                      <ArrowRightIcon className="btn-icon-xs" />
                    </button>
                    <button
                      type="button"
                      className="btn btn-secondary btn-sm"
                      onClick={() => onJumpToTab('questions', role.id)}
                    >
                      <span>审核题库</span>
                      <ArrowRightIcon className="btn-icon-xs" />
                    </button>
                    <button
                      type="button"
                      className="btn btn-ghost btn-sm"
                      onClick={() => onJumpToTab('runs', role.id)}
                    >
                      <span>运行轨迹</span>
                      <ArrowRightIcon className="btn-icon-xs" />
                    </button>
                  </div>
                </div>
              </article>
            );
          })}
        </section>
      )}

      <section className="panel" aria-labelledby="roles-overview-heading">
        <div className="panel-header">
          <div>
            <h2 id="roles-overview-heading">岗位配置与内容分布</h2>
            <p className="muted-copy small">按岗位查看能力项、知识资料与题库统计，点击快捷入口可跳转处理</p>
          </div>
          <button
            type="button"
            className="btn btn-secondary"
            onClick={onRetryRoles}
            disabled={rolesStatus === 'loading'}
          >
            {rolesStatus === 'loading' ? '加载中…' : '刷新岗位统计'}
          </button>
        </div>

        {rolesStatus === 'loading' && roles.length === 0 && (
          <div className="state-box" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>正在加载岗位统计数据…</span>
          </div>
        )}

        {rolesStatus === 'error' && (
          <div className="alert alert-danger row-between" role="alert">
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
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>岗位名称</th>
                  <th>能力项</th>
                  <th>知识文档</th>
                  <th>题目数</th>
                  <th>快捷操作</th>
                </tr>
              </thead>
              <tbody>
                {roles.map((role) => (
                  <tr key={role.id}>
                    <td>
                      <div className="cell-title">{role.name}</div>
                      <code className="code-inline">{role.id}</code>
                    </td>
                    <td>
                      <strong>{role.skill_count}</strong>
                      {role.skills && role.skills.length > 0 && (
                        <span className="cell-sub">
                          {role.skills.map((s) => s.name).join(' · ')}
                        </span>
                      )}
                    </td>
                    <td>
                      <strong>{role.document_count}</strong>
                      {role.chunk_count !== undefined && (
                        <span className="cell-sub">{role.chunk_count} 个切片</span>
                      )}
                    </td>
                    <td>
                      <strong>{role.question_count}</strong>
                      {(role.approved_question_count !== undefined ||
                        role.pending_question_count !== undefined) && (
                        <span className="cell-sub">
                          通过 {role.approved_question_count ?? 0} · 待审 {role.pending_question_count ?? 0}
                        </span>
                      )}
                    </td>
                    <td>
                      <div className="action-row">
                        <button
                          type="button"
                          className="btn btn-ghost btn-sm"
                          onClick={() => onJumpToTab('knowledge', role.id)}
                        >
                          <span>知识库</span>
                          <ArrowRightIcon className="btn-icon-xs" />
                        </button>
                        <button
                          type="button"
                          className="btn btn-ghost btn-sm"
                          onClick={() => onJumpToTab('questions', role.id)}
                        >
                          <span>题库</span>
                          <ArrowRightIcon className="btn-icon-xs" />
                        </button>
                        <button
                          type="button"
                          className="btn btn-ghost btn-sm"
                          onClick={() => onJumpToTab('runs', role.id)}
                        >
                          <span>运行记录</span>
                          <ArrowRightIcon className="btn-icon-xs" />
                        </button>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </div>
  );
}
