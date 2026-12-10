import { useEffect, useState } from 'react';
import { fetchCaseSubmissions, submitCaseReview } from '../api';
import type { CaseSubmission } from '../api';
import { formatDateTime } from './StatusBadge';

export function CaseReviews() {
  const [status, setStatus] = useState<'pending' | 'reviewed'>('pending');
  const [offset, setOffset] = useState(0);
  const [revision, setRevision] = useState(0);
  const [page, setPage] = useState<{ items: CaseSubmission[]; has_more: boolean } | null>(null);
  const [error, setError] = useState('');
  const [saved, setSaved] = useState(false);
  const [selected, setSelected] = useState<CaseSubmission | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    setPage(null);
    setError('');
    void fetchCaseSubmissions(status, offset, controller.signal).then(
      (next) => {
        if (controller.signal.aborted) return;
        if (!next.items.length && offset > 0) setOffset(Math.max(0, offset - 20));
        setPage(next);
      },
      (failure: unknown) => {
        if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : '读取失败');
      },
    );
    return () => controller.abort();
  }, [status, offset, revision]);

  return (
    <section className="panel" aria-labelledby="case-reviews-title">
      <div className="panel-header">
        <div>
          <h2 id="case-reviews-title">实战作答复核</h2>
          <p className="muted-copy">按评分标准给分并填写反馈，学员可以在实战记录中查看结果。</p>
        </div>
        <label className="field">复核状态
          <select value={status} onChange={(event) => {
            setStatus(event.target.value === 'reviewed' ? 'reviewed' : 'pending');
            setOffset(0); setSelected(null); setSaved(false);
          }}>
            <option value="pending">待复核</option>
            <option value="reviewed">已复核</option>
          </select>
        </label>
      </div>
      {saved && <p role="status">复核已保存。</p>}
      {error && <p role="alert">{error} <button className="btn btn-secondary" onClick={() => setRevision(n => n + 1)}>重试</button></p>}
      {!page && !error && <p role="status">正在读取作答记录…</p>}
      {page && page.items.length === 0 && <p>暂无{status === 'pending' ? '待复核' : '已复核'}的作答。</p>}
      {page?.items.map(item => (
        <div key={item.id} className="subcard">
          <strong>{item.skill_name ?? item.role_id}</strong>
          <p>{formatDateTime(item.submitted_at)} · {status === 'pending' ? '规则初评' : '人工成绩'} {item.result.total_score}/{item.result.max_score}</p>
          <button className="btn btn-secondary" type="button" onClick={() => { setSelected(item); setSaved(false); }}>
            {status === 'pending' ? '查看并评分' : '查看结果'}
          </button>
        </div>
      ))}
      {page && (page.has_more || offset > 0) && (
        <div className="row-between">
          <button className="btn btn-secondary" disabled={!offset} onClick={() => { setSelected(null); setOffset(offset - 20); }}>上一页</button>
          <button className="btn btn-secondary" disabled={!page.has_more} onClick={() => { setSelected(null); setOffset(offset + 20); }}>下一页</button>
        </div>
      )}
      {selected && <ReviewDetail key={selected.id} item={selected} close={() => setSelected(null)} saved={() => {
        setSelected(null); setSaved(true); setRevision(n => n + 1);
      }} />}
    </section>
  );
}

function ReviewDetail({ item, close, saved }: { item: CaseSubmission; close: () => void; saved: () => void }) {
  const criteria = item.result.rubric_breakdown;
  const [scores, setScores] = useState(() => criteria.map(() => ({ score: '', feedback: '' })));
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const pending = item.result.grading_mode === 'rule_pending_review';
  const valid = criteria.length > 0 && scores.every(({ score, feedback }, idx) =>
    /^[0-9]+$/.test(score) && Number(score) <= criteria[idx].max_score && feedback.trim());

  return (
    <form className="tab-stack" onSubmit={async (event) => {
      event.preventDefault();
      if (busy || !pending || !valid) return;
      setBusy(true); setError('');
      try {
        await submitCaseReview(item.id, scores.map(row => ({ score: Number(row.score), feedback: row.feedback.trim() })), note.trim());
        saved();
      } catch (failure) {
        setError(failure instanceof Error ? failure.message : '复核保存失败');
      } finally {
        setBusy(false);
      }
    }}>
      <div className="row-between"><h3>作答与评分</h3><button type="button" className="btn btn-secondary" disabled={busy} onClick={close}>关闭</button></div>
      <p>{item.prompt}</p>
      <pre className="json-pre" style={{ whiteSpace: 'pre-wrap' }}>{item.answer}</pre>
      {criteria.map((criterion, idx) => (
        <fieldset className="subcard" key={idx} disabled={busy || !pending}>
          <legend>{criterion.criterion}（满分 {criterion.max_score}）</legend>
          <p>{pending ? '规则初评' : '人工评分'} {criterion.score} · {criterion.feedback}</p>
          {pending && <>
            <label className="field">评分<input type="number" min={0} max={criterion.max_score} step={1} required value={scores[idx].score}
              onChange={event => setScores(rows => rows.map((row, i) => i === idx ? { ...row, score: event.target.value } : row))} /></label>
            <label className="field">反馈<textarea maxLength={1000} required value={scores[idx].feedback}
              onChange={event => setScores(rows => rows.map((row, i) => i === idx ? { ...row, feedback: event.target.value } : row))} /></label>
          </>}
        </fieldset>
      ))}
      {pending ? <>
        <label className="field">总评（选填）<textarea maxLength={2000} disabled={busy} value={note} onChange={event => setNote(event.target.value)} /></label>
        <button className="btn btn-primary" type="submit" disabled={busy || !valid}>{busy ? '保存中…' : '提交正式成绩'}</button>
      </> : item.result.suggestions.map((text, idx) => <p key={idx}>{text}</p>)}
      {error && <p role="alert">{error}</p>}
    </form>
  );
}
