"""Import a role's checked-in Markdown into the knowledge catalogue."""

import argparse
import re
from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.database import engine
from app.models import Chunk, Document, Role

ATX_HEADING = re.compile(r"^ {0,3}(#{1,6})[ \t]+(.+?)\s*$")
FENCE = re.compile(r"^ {0,3}(`{3,}|~{3,})(.*)$")


@dataclass(frozen=True)
class Section:
    heading: str
    start_line: int
    text: str


@dataclass(frozen=True)
class MarkdownDocument:
    source_path: str
    title: str
    content_sha256: str
    sections: list[Section]


def parse_document(path: Path, role_id: str) -> MarkdownDocument:
    raw = path.read_bytes()
    title = path.stem
    found_title = False
    heading = title
    fence: str | None = None
    sections: list[Section] = []
    body: list[str] = []
    start_line = 1

    def save_section() -> None:
        content = "\n".join(body).strip()
        if content:
            sections.append(Section(heading, start_line, content))
        body.clear()

    for line_number, line in enumerate(raw.decode("utf-8-sig").splitlines(), start=1):
        marker = FENCE.match(line)
        if marker:
            run, suffix = marker.groups()
            if fence is None:
                fence = run
            elif run[0] == fence[0] and len(run) >= len(fence) and not suffix.strip():
                fence = None
        else:
            match = ATX_HEADING.match(line) if fence is None else None
            if match:
                save_section()
                level, heading_text = match.groups()
                heading = re.sub(r"[ \t]+#+$", "", heading_text).strip()
                if len(level) == 1 and not found_title:
                    title = heading
                    found_title = True
                continue

        if not body and not line.strip():
            continue
        if not body:
            start_line = line_number
        body.append(line)

    save_section()
    return MarkdownDocument(
        source_path=f"knowledge/{role_id}/{path.name}",
        title=title,
        content_sha256=sha256(raw).hexdigest(),
        sections=sections,
    )


def import_knowledge(root: Path, role_id: str) -> tuple[int, int]:
    if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,63}", role_id):
        raise ValueError("Invalid role ID.")

    root = root.resolve()
    role_directory = root / role_id
    if not role_directory.is_dir() or role_directory.is_symlink():
        raise ValueError(f"Role directory is missing or is a symlink: {role_directory}")

    documents = []
    for path in sorted(role_directory.glob("*.md")):
        if path.is_symlink() or not path.is_file():
            raise ValueError(f"Expected a Markdown file: {path}")
        documents.append(parse_document(path, role_id))

    active_versions = {(doc.source_path, doc.content_sha256) for doc in documents}
    with Session(engine) as session, session.begin():
        if session.get(Role, role_id, with_for_update=True) is None:
            raise ValueError(f"Unknown role ID: {role_id}")

        versions = {
            (doc.source_path, doc.content_sha256): doc
            for doc in session.scalars(select(Document).where(Document.role_id == role_id))
        }
        for version, document in versions.items():
            document.active = version in active_versions

        for source in documents:
            if (source.source_path, source.content_sha256) in versions:
                continue

            document = Document(
                role_id=role_id,
                source_path=source.source_path,
                title=source.title,
                content_sha256=source.content_sha256,
                active=True,
            )
            session.add(document)
            session.flush()
            session.add_all(
                Chunk(
                    document_id=document.id,
                    heading=section.heading,
                    start_line=section.start_line,
                    text=section.text,
                )
                for section in source.sections
            )

    return len(documents), sum(len(doc.sections) for doc in documents)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("role_id")
    parser.add_argument("--root", type=Path, default=Path("/knowledge"))
    args = parser.parse_args()
    try:
        document_count, chunk_count = import_knowledge(args.root, args.role_id)
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")
    print(f"Active documents: {document_count}. Sections: {chunk_count}.")
