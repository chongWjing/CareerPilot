// Adapted from StudyMate frontend/src/lib/ragSource.ts.
function cleanSourceLabel(source: string | null | undefined) {
  return (source || '')
    .replace(/^AI\s*生成\s*[·._—-]?\s*/i, '')
    .replace(/^AI\s*generated\s*[·._—-]?\s*/i, '')
    .trim();
}

export function formatSourceLabel(source: string) {
  const cleaned = cleanSourceLabel(source)
    .replace(/^教材(?:原文)?\s*[·._—-]?\s*/i, '')
    .trim();
  return cleaned || '岗位资料';
}
