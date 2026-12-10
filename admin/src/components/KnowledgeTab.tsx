import { ChangeEvent, FormEvent, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  fetchAdminDocuments,
  fetchAdminImports,
  uploadAdminDocument,
} from '../api';
import KnowledgeSearch from '../KnowledgeSearch';
import type { AdminDocument, AdminRoleSummary, ImportBatch } from '../types';
import { formatDateTime, roleDisplayName, StatusBadge } from './StatusBadge';

interface KnowledgeTabProps {
  roles: AdminRoleSummary[];
  initialRoleFilter?: string;
  onDataChanged?: () => void;
}

const ALLOWED_EXTENSIONS = ['.md', '.txt', '.pdf'];

function hasAllowedExtension(filename: string): boolean {
  const lower = filename.toLowerCase();
  return ALLOWED_EXTENSIONS.some((ext) => lower.endsWith(ext));
}

function stripExtension(filename: string): string {
  return filename.replace(/\.(md|txt|pdf)$/i, '').trim();
}

export function KnowledgeTab({
  roles,
  initialRoleFilter = '',
  onDataChanged,
}: KnowledgeTabProps) {
  const [roleFilter, setRoleFilter] = useState(initialRoleFilter);
  const [docs, setDocs] = useState<AdminDocument[]>([]);
  const [docsState, setDocsState] = useState<'loading' | 'ready' | 'error'>('loading');
  const [docsError, setDocsError] = useState<string | null>(null);

  const [imports, setImports] = useState<ImportBatch[]>([]);
  const [importsState, setImportsState] = useState<'loading' | 'ready' | 'error'>('loading');
  const [importsError, setImportsError] = useState<string | null>(null);

  const [uploadRoleId, setUploadRoleId] = useState(initialRoleFilter || roles[0]?.id || '');
  const [uploadTitle, setUploadTitle] = useState('');
  const [selectedFile, setSelectedFile] = useState<File | null>(null);
  const [uploading, setUploading] = useState(false);
  const [uploadError, setUploadError] = useState<string | null>(null);
  const [uploadSuccess, setUploadSuccess] = useState<string | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  const roleMap = useMemo(() => new Map(roles.map((r) => [r.id, r.name])), [roles]);

  useEffect(() => {
    if (initialRoleFilter) {
      setRoleFilter(initialRoleFilter);
      setUploadRoleId(initialRoleFilter);
    }
  }, [initialRoleFilter]);

  useEffect(() => {
    if (!uploadRoleId && roles.length > 0) {
      setUploadRoleId(roles[0].id);
    }
  }, [roles, uploadRoleId]);

  const loadDocuments = useCallback(
    async (signal?: AbortSignal) => {
      setDocsState('loading');
      setDocsError(null);
      try {
        const items = await fetchAdminDocuments(roleFilter || undefined, signal);
        if (signal?.aborted) return;
        setDocs(items);
        setDocsState('ready');
      } catch (err) {
        if (signal?.aborted) return;
        setDocsError(err instanceof Error ? err.message : '文档列表加载失败');
        setDocsState('error');
      }
    },
    [roleFilter],
  );

  const loadImports = useCallback(
    async (signal?: AbortSignal) => {
      setImportsState('loading');
      setImportsError(null);
      try {
        const items = await fetchAdminImports(roleFilter || undefined, signal);
        if (signal?.aborted) return;
        setImports(items);
        setImportsState('ready');
      } catch (err) {
        if (signal?.aborted) return;
        setImportsError(err instanceof Error ? err.message : '导入日志加载失败');
        setImportsState('error');
      }
    },
    [roleFilter],
  );

  useEffect(() => {
    const controller = new AbortController();
    void loadDocuments(controller.signal);
    void loadImports(controller.signal);
    return () => controller.abort();
  }, [loadDocuments, loadImports]);

  function handleFileChange(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0] ?? null;
    setUploadError(null);
    setUploadSuccess(null);
    if (!file) {
      setSelectedFile(null);
      return;
    }
    if (!hasAllowedExtension(file.name)) {
      setSelectedFile(null);
      setUploadError('仅支持 .md、.txt 或 .pdf 格式的知识文档');
      event.target.value = '';
      return;
    }
    setSelectedFile(file);
    if (!uploadTitle.trim()) {
      setUploadTitle(stripExtension(file.name));
    }
  }

  async function handleUpload(event: FormEvent) {
    event.preventDefault();
    setUploadError(null);
    setUploadSuccess(null);

    if (!uploadRoleId) {
      setUploadError('请选择目标岗位');
      return;
    }
    if (!uploadTitle.trim()) {
      setUploadError('请填写文档标题');
      return;
    }
    if (!selectedFile) {
      setUploadError('请选择要上传的 .md、.txt 或 .pdf 文件');
      return;
    }
    if (!hasAllowedExtension(selectedFile.name)) {
      setUploadError('文件格式不受支持，仅允许 .md / .txt / .pdf');
      return;
    }

    setUploading(true);
    try {
      const res = await uploadAdminDocument({
        roleId: uploadRoleId,
        title: uploadTitle.trim(),
        file: selectedFile,
      });
      const chunkCount = typeof res.chunk_count === 'number' ? res.chunk_count : undefined;
      const vectorizedCount =
        typeof res.vectorized_count === 'number' ? res.vectorized_count : undefined;
      const statusText = typeof res.status === 'string' ? `（状态：${res.status}）` : '';
      const statsText =
        chunkCount !== undefined
          ? `，生成 ${chunkCount} 个切片${vectorizedCount !== undefined ? `、已向量化 ${vectorizedCount} 个` : ''}`
          : '';
      setUploadSuccess(`“${uploadTitle.trim()}”已入库${statsText}${statusText}`);
      setUploadTitle('');
      setSelectedFile(null);
      if (fileInputRef.current) fileInputRef.current.value = '';
      void loadDocuments();
      void loadImports();
      onDataChanged?.();
    } catch (err) {
      setUploadError(err instanceof Error ? err.message : '文档上传失败，请检查内容后重试');
    } finally {
      setUploading(false);
    }
  }

  return (
    <div className="tab-stack">
      <div className="page-head">
        <div>
          <h1>知识库与检索</h1>
          <p className="muted-copy">
            上传岗位文档切块入库，追踪文档版本、向量化覆盖率、导入批次日志及真实召回调试。
          </p>
        </div>

        <div className="filter-bar">
          <label className="field field-inline">
            <span>岗位筛选</span>
            <select value={roleFilter} onChange={(e) => setRoleFilter(e.target.value)}>
              <option value="">全部岗位</option>
              {roles.map((r) => (
                <option key={r.id} value={r.id}>
                  {r.name}
                </option>
              ))}
            </select>
          </label>
          <button
            type="button"
            className="btn btn-secondary"
            onClick={() => {
              void loadDocuments();
              void loadImports();
            }}
            disabled={docsState === 'loading' || importsState === 'loading'}
          >
            刷新列表
          </button>
        </div>
      </div>

      <section className="panel" aria-labelledby="upload-doc-heading">
        <div className="panel-header">
          <div>
            <h2 id="upload-doc-heading">上传知识文档</h2>
            <p className="muted-copy small">
              支持 <code>.md</code> / <code>.txt</code> / <code>.pdf</code>，提交至{' '}
              <code>POST /api/v1/admin/documents/upload</code>
            </p>
          </div>
        </div>

        {uploadError && (
          <div className="alert alert-danger" role="alert">
            {uploadError}
          </div>
        )}
        {uploadSuccess && (
          <div className="alert alert-success" role="status">
            {uploadSuccess}
          </div>
        )}

        <form className="upload-form" onSubmit={handleUpload}>
          <label className="field">
            <span>所属岗位</span>
            <select
              value={uploadRoleId}
              onChange={(e) => setUploadRoleId(e.target.value)}
              disabled={uploading || roles.length === 0}
              required
            >
              {roles.length === 0 && <option value="">暂无可用岗位</option>}
              {roles.map((role) => (
                <option key={role.id} value={role.id}>
                  {role.name}
                </option>
              ))}
            </select>
          </label>

          <label className="field">
            <span>文档标题</span>
            <input
              type="text"
              value={uploadTitle}
              placeholder="例如：AI 产品灰度发布规范"
              onChange={(e) => setUploadTitle(e.target.value)}
              maxLength={200}
              disabled={uploading}
              required
            />
          </label>

          <label className="field">
            <span>选择文件（.md / .txt / .pdf）</span>
            <input
              ref={fileInputRef}
              type="file"
              accept=".md,.txt,.pdf"
              onChange={handleFileChange}
              disabled={uploading}
              required
            />
          </label>

          <button
            type="submit"
            className="btn btn-primary"
            disabled={uploading || !uploadRoleId || !selectedFile}
          >
            {uploading ? '正在解析入库…' : '上传并入库'}
          </button>
        </form>
      </section>

      <section className="panel" aria-labelledby="active-docs-heading">
        <div className="panel-header">
          <div>
            <h2 id="active-docs-heading">知识文档版本</h2>
            <p className="muted-copy small">
              共 {docs.length} 份记录 · 展示生效状态、内容哈希与向量化覆盖数
            </p>
          </div>
        </div>

        {docsState === 'loading' && (
          <div className="state-box" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>正在加载文档列表…</span>
          </div>
        )}

        {docsState === 'error' && (
          <div className="alert alert-danger row-between" role="alert">
            <span>{docsError ?? '文档列表加载失败'}</span>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={() => void loadDocuments()}
            >
              重试
            </button>
          </div>
        )}

        {docsState === 'ready' && docs.length === 0 && (
          <div className="state-box" role="status">
            <span>当前筛选条件下暂无已入库文档。</span>
          </div>
        )}

        {docsState === 'ready' && docs.length > 0 && (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>文档标题</th>
                  <th>岗位</th>
                  <th>来源路径</th>
                  <th>版本哈希</th>
                  <th>状态</th>
                  <th>切片 / 向量覆盖</th>
                </tr>
              </thead>
              <tbody>
                {docs.map((doc) => {
                  const pct =
                    doc.chunk_count > 0
                      ? Math.round((doc.vectorized_count / doc.chunk_count) * 100)
                      : 0;
                  return (
                    <tr key={String(doc.id)}>
                      <td>
                        <div className="cell-title">{doc.title}</div>
                      </td>
                      <td>{doc.role_name || roleDisplayName(doc.role_id, roleMap)}</td>
                      <td>
                        <code className="code-inline">{doc.source_path}</code>
                      </td>
                      <td>
                        <code className="code-inline" title={doc.content_sha256}>
                          {doc.content_sha256 ? doc.content_sha256.slice(0, 12) : '—'}
                        </code>
                      </td>
                      <td>
                        <StatusBadge status={doc.active ? 'active' : 'inactive'} />
                      </td>
                      <td>
                        <div className="metric-cell">
                          <div className="metric-cell-head">
                            <strong>
                              {doc.vectorized_count} / {doc.chunk_count}
                            </strong>
                            <span className="muted-copy small">{pct}%</span>
                          </div>
                          <div className="metric-bar metric-bar-sm" aria-hidden="true">
                            <div
                              className={`metric-bar-fill ${pct >= 80 ? 'tone-success' : pct > 0 ? 'tone-primary' : 'tone-muted'}`}
                              style={{ width: `${pct}%` }}
                            />
                          </div>
                        </div>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <section className="panel" aria-labelledby="imports-heading">
        <div className="panel-header">
          <div>
            <h2 id="imports-heading">导入批次日志</h2>
            <p className="muted-copy small">
              记录每次文档导入或上传的切片、向量化结果及错误详情
            </p>
          </div>
        </div>

        {importsState === 'loading' && (
          <div className="state-box" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>正在加载导入批次…</span>
          </div>
        )}

        {importsState === 'error' && (
          <div className="alert alert-danger row-between" role="alert">
            <span>{importsError ?? '导入日志加载失败'}</span>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={() => void loadImports()}
            >
              重试
            </button>
          </div>
        )}

        {importsState === 'ready' && imports.length === 0 && (
          <div className="state-box" role="status">
            <span>暂无导入批次记录。</span>
          </div>
        )}

        {importsState === 'ready' && imports.length > 0 && (
          <div className="table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>创建时间</th>
                  <th>岗位</th>
                  <th>来源</th>
                  <th>状态</th>
                  <th>文档 / 切片 / 向量</th>
                  <th>完成时间</th>
                  <th>错误详情</th>
                </tr>
              </thead>
              <tbody>
                {imports.map((batch) => (
                  <tr key={batch.id}>
                    <td>{formatDateTime(batch.created_at)}</td>
                    <td>{roleDisplayName(batch.role_id, roleMap)}</td>
                    <td>
                      <div className="cell-title">{batch.source_name}</div>
                      <span className="cell-sub">{batch.source_type}</span>
                    </td>
                    <td>
                      <StatusBadge status={batch.status} />
                    </td>
                    <td>
                      <strong>
                        {batch.doc_count} 篇 · {batch.chunk_count} 块 · {batch.vectorized_count} 向量
                      </strong>
                    </td>
                    <td>{formatDateTime(batch.finished_at)}</td>
                    <td className="error-cell">
                      {batch.error_detail ? (
                        <span className="text-danger">{batch.error_detail}</span>
                      ) : (
                        '—'
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <KnowledgeSearch roles={roles} selectedRoleId={roleFilter || undefined} />
    </div>
  );
}
