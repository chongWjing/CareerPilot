"""Role-scoped lexical search adapted from StudyMate's app/rag/engine.py."""

import math
import re
from collections import Counter
from dataclasses import dataclass


@dataclass(frozen=True)
class SearchSection:
    chunk_id: int
    heading: str
    content: str


_CJK_RUN = re.compile(r"[一-鿿㐀-䶿]+")
_WORD = re.compile(r"[a-z0-9_]+")


def _tokenize(text: str) -> list[str]:
    """Use whole words for English and adjacent bigrams for Chinese."""
    tokens = _WORD.findall(text.casefold())
    for run in _CJK_RUN.findall(text):
        if len(run) == 1:
            tokens.append(run)
        else:
            tokens.extend(run[i:i + 2] for i in range(len(run) - 1))
    return tokens


class BM25Engine:
    """Score one filtered corpus, using document frequency within the requested role."""

    K1 = 1.5
    B = 0.75

    def __init__(self, sections: list[SearchSection]):
        self.sections = sections
        self._token_counts = []
        self._doc_lengths = []
        self._df: Counter[str] = Counter()
        for section in sections:
            tokens = _tokenize(f"{section.heading}\n{section.content}")
            counts = Counter(tokens)
            self._token_counts.append(counts)
            self._doc_lengths.append(len(tokens))
            self._df.update(counts.keys())
        self._avgdl = sum(self._doc_lengths) / len(sections) if sections else 0.0

    def search(self, query: str, limit: int) -> list[int]:
        query = query.casefold()
        terms = dict.fromkeys(_tokenize(query))
        n = len(self.sections)
        idf = {term: math.log1p((n - df + 0.5) / (df + 0.5))
               for term in terms if (df := self._df[term])}
        ranked = []
        for section, counts, length in zip(self.sections, self._token_counts, self._doc_lengths):
            norm = self.K1 * (1 - self.B + self.B * length / (self._avgdl or 1.0))
            score = sum(
                weight * count * (self.K1 + 1) / (count + norm)
                for term, weight in idf.items() if (count := counts[term])
            )
            # Preserve literal scanning for single Chinese characters and punctuation.
            heading_match = query in section.heading.casefold()
            exact = 2 if heading_match else int(query in section.content.casefold())
            if score or exact:
                ranked.append((exact, score, section.chunk_id))
        ranked.sort(key=lambda item: (-item[0], -item[1], item[2]))
        return [chunk_id for _, _, chunk_id in ranked[:limit]]
