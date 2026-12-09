"""Wrong-answer feedback adapted from StudyMate's app/quiz/adaptive.py."""

from collections import Counter
from collections.abc import Iterable


def effective_error_tags(stored_tags: Iterable[str] | None) -> list[str]:
    """Prefer the question author's option-specific feedback for this pilot bank."""
    clean = list(dict.fromkeys(
        tag.strip() for tag in (stored_tags or []) if tag.strip() and tag.strip() != "未作答"
    ))[:3]
    return clean or ["概念辨析"]


def summarize_error_focus(tag_groups: Iterable[Iterable[str]], limit: int = 3) -> list[dict]:
    """Return recent high-frequency error skills, excluding the non-skill tag '未作答'."""
    counts = Counter(tag for tags in tag_groups for tag in tags if tag and tag != "未作答")
    return [{"tag": tag, "count": count} for tag, count in counts.most_common(limit)]
