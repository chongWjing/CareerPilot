const STATUS_META: Record<string, { label: string; tone: string }> = {
  healthy: { label: '服务正常', tone: 'success' },
  unavailable: { label: '暂不可用', tone: 'danger' },
  loading: { label: '检查中', tone: 'muted' },

  active: { label: '生效中', tone: 'success' },
  inactive: { label: '历史版本', tone: 'muted' },

  completed: { label: '已完成', tone: 'success' },
  succeeded: { label: '成功', tone: 'success' },
  success: { label: '成功', tone: 'success' },
  partial: { label: '部分完成', tone: 'warning' },
  incomplete: { label: '部分完成', tone: 'warning' },
  skipped: { label: '缺测', tone: 'muted' },
  not_run: { label: '尚未运行', tone: 'muted' },

  rule_pending_review: { label: '规则初评', tone: 'warning' },
  llm: { label: 'AI 初评', tone: 'info' },
  llm_rubric: { label: 'AI 初评', tone: 'info' },
  llm_pending_review: { label: 'AI 初评', tone: 'info' },
  human_reviewed: { label: '人工复核', tone: 'success' },
  pending: { label: '待复核', tone: 'warning' },
  reviewed: { label: '已复核', tone: 'success' },

  approved: { label: '已通过', tone: 'success' },
  rejected: { label: '已驳回', tone: 'danger' },
  draft: { label: '待审核', tone: 'warning' },

  queued: { label: '排队中', tone: 'muted' },
  running: { label: '运行中', tone: 'info' },
  published: { label: '已发布', tone: 'success' },
  failed: { label: '失败', tone: 'danger' },
  interrupted: { label: '已中断', tone: 'warning' },

  basic: { label: '基础', tone: 'muted' },
  medium: { label: '进阶', tone: 'info' },
  challenge: { label: '挑战', tone: 'warning' },

  mcq: { label: '单选题', tone: 'info' },
  practical_case: { label: '岗位实战案例', tone: 'accent' },

  hybrid: { label: '混合 RRF', tone: 'success' },
  lexical: { label: '词法 BM25', tone: 'info' },
  semantic: { label: '向量语义', tone: 'accent' },
  auto: { label: '自动', tone: 'muted' },
};

export function StatusBadge({
  status,
  labelOverride,
}: {
  status: string;
  labelOverride?: string;
}) {
  const key = status.toLowerCase();
  const meta = STATUS_META[key] ?? { label: status, tone: 'muted' };
  return (
    <span className={`badge badge-${meta.tone}`}>
      <i aria-hidden="true" />
      {labelOverride ?? meta.label}
    </span>
  );
}

export function formatDateTime(value: string | null | undefined): string {
  if (!value) return '—';
  const parsed = new Date(value);
  if (Number.isNaN(parsed.getTime())) return value;
  return parsed.toLocaleString('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  });
}

export function truncateId(id: string, head = 8): string {
  if (!id) return '—';
  return id.length > head + 4 ? `${id.slice(0, head)}…` : id;
}

export function roleDisplayName(roleId: string, roleMap: Map<string, string>): string {
  return roleMap.get(roleId) ?? roleId;
}
