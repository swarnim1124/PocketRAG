from contextlib import contextmanager
from datetime import datetime, timezone
from hashlib import sha256
from pathlib import Path
from threading import RLock
from uuid import uuid4
import logging
import os
import sqlite3

import faiss
import numpy as np

from .parsers import chunks

logger = logging.getLogger(__name__)


class Store:
    """SQLite is authoritative. A generation marker makes FAISS recoverable."""
    def __init__(self, root: Path, encoder):
        self.root = root
        self.encoder = encoder
        self.lock = RLock()
        root.mkdir(parents=True, exist_ok=True)
        self.cached_index = None
        self.cached_version = None
        self.index_path = root / "chunks.faiss"
        self.marker = root / "index.version"
        with self.connection() as db:
            db.executescript("""
                CREATE TABLE IF NOT EXISTS documents (
                    id TEXT PRIMARY KEY, name TEXT, file_type TEXT, size INTEGER,
                    uploaded_at TEXT, status TEXT, progress INTEGER, error TEXT,
                    digest TEXT UNIQUE, contents BLOB
                );
                CREATE TABLE IF NOT EXISTS chunks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, document_id TEXT
                    REFERENCES documents(id) ON DELETE CASCADE,
                    page INTEGER, text TEXT, vector BLOB
                );
                CREATE TABLE IF NOT EXISTS generation (version INTEGER);
                INSERT INTO generation SELECT 0 WHERE NOT EXISTS(SELECT 1 FROM generation);
                UPDATE documents SET status='failed', progress=0,
                    error='Processing interrupted. Re-upload to retry.'
                    WHERE status IN ('queued','processing');
            """)

    @contextmanager
    def connection(self):
        db = sqlite3.connect(self.root / "pocketrag.sqlite3", timeout=20)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA foreign_keys=ON")
        try:
            with db:
                yield db
        finally:
            db.close()

    def documents(self):
        with self.connection() as db:
            return [dict(row) for row in db.execute(
                "SELECT id,name,file_type,size,uploaded_at,status,progress,error "
                "FROM documents ORDER BY uploaded_at DESC"
            )]

    def get(self, document_id):
        with self.connection() as db:
            row = db.execute("SELECT id,name,file_type,size,uploaded_at,status,progress,error "
                             "FROM documents WHERE id=?", (document_id,)).fetchone()
            if row is None:
                raise KeyError(document_id)
            return dict(row)

    def upload(self, name, kind, data):
        digest = sha256(data).hexdigest()
        with self.lock, self.connection() as db:
            existing = db.execute("SELECT id,status FROM documents WHERE digest=?", (digest,)).fetchone()
            if existing:
                if existing["status"] != "failed":
                    return existing["id"], False
                db.execute("UPDATE documents SET status='queued',progress=0,error=NULL WHERE id=?",
                           (existing["id"],))
                return existing["id"], True
            document_id = uuid4().hex
            db.execute("INSERT INTO documents VALUES (?,?,?,?,?,'queued',0,NULL,?,?)",
                       (document_id, name, kind, len(data), datetime.now(timezone.utc).isoformat(),
                        digest, data))
            return document_id, True

    def process(self, document_id):
        try:
            with self.connection() as db:
                row = db.execute("SELECT contents,file_type FROM documents WHERE id=?",
                                 (document_id,)).fetchone()
                if row is None:
                    return
                db.execute("UPDATE documents SET status='processing', progress=10 WHERE id=?",
                           (document_id,))
            parts = chunks(row["contents"], row["file_type"])
            vectors = []
            for start in range(0, len(parts), 32):
                vectors.extend(self.encoder([text for _, text in parts[start:start + 32]]))
                with self.connection() as db:
                    db.execute("UPDATE documents SET progress=? WHERE id=?",
                               (20 + 75 * len(vectors) // len(parts), document_id))
            with self.lock:
                with self.connection() as db:
                    if db.execute("SELECT id FROM documents WHERE id=?", (document_id,)).fetchone() is None:
                        return
                    db.executemany("INSERT INTO chunks(document_id,page,text,vector) VALUES (?,?,?,?)",
                                   [(document_id, page, text, np.asarray(vector, dtype="float32").tobytes())
                                    for (page, text), vector in zip(parts, vectors, strict=True)])
                    db.execute("UPDATE documents SET status='ready',progress=100 WHERE id=?", (document_id,))
                    db.execute("UPDATE generation SET version=version+1")
                self.index()
        except Exception as error:
            logger.exception("Document processing failed for %s", document_id)
            with self.connection() as db:
                db.execute("UPDATE documents SET status='failed',progress=0,error=? "
                           "WHERE id=? AND status!='ready'",
                           ((str(error)[:180] if isinstance(error, ValueError)
                             else "Unable to parse or index the document."), document_id))

    def rename(self, document_id, name):
        with self.connection() as db:
            if not db.execute("UPDATE documents SET name=? WHERE id=?", (name, document_id)).rowcount:
                raise KeyError(document_id)
        return self.get(document_id)

    def delete(self, document_id):
        with self.lock:
            with self.connection() as db:
                if not db.execute("DELETE FROM documents WHERE id=?", (document_id,)).rowcount:
                    raise KeyError(document_id)
                db.execute("UPDATE generation SET version=version+1")
            self.index()

    def index(self):
        with self.connection() as db:
            version = "flat-v2:" + str(db.execute("SELECT version FROM generation").fetchone()[0])
            if self.cached_version == version:
                return self.cached_index
            try:
                if self.marker.read_text() == version:
                    self.cached_index = faiss.read_index(str(self.index_path))
                    self.cached_version = version
                    return self.cached_index
            except (OSError, RuntimeError):
                pass
            rows = db.execute("SELECT id,vector FROM chunks ORDER BY id").fetchall()
        index = faiss.IndexFlatIP(384)
        if rows:
            index.add(np.stack([np.frombuffer(row["vector"], dtype="float32") for row in rows]))
        temporary = self.index_path.with_suffix(".tmp")
        faiss.write_index(index, str(temporary))
        os.replace(temporary, self.index_path)
        self.marker.write_text(version)
        self.cached_index = index
        self.cached_version = version
        return index

    def sources(self, selected, query=None, limit=5, minimum=0.0):
        with self.lock, self.connection() as db:
            for document_id in selected:
                document = self.get(document_id)
                if document["status"] != "ready":
                    raise ValueError("Wait until all selected documents are ready.")
            rows = db.execute("SELECT c.id,c.document_id,c.page,c.text,d.name "
                              "FROM chunks c JOIN documents d ON c.document_id=d.id ORDER BY c.id")
            rows = rows.fetchall()
            positions = [index for index, row in enumerate(rows)
                         if not selected or row["document_id"] in selected]
            allowed = {rows[index]["id"]: dict(rows[index]) for index in positions}
            if not allowed:
                return []
            if query is None:
                groups = {}
                for row in allowed.values():
                    groups.setdefault(row["document_id"], []).append(row)
                # Sample throughout each document and interleave the documents.
                ranked = []
                for position in range(limit):
                    for group in groups.values():
                        count = min(limit, len(group))
                        if position < count:
                            offset = position * (len(group) - 1) // max(count - 1, 1)
                            ranked.append((group[offset]["id"], None))
            else:
                index = self.index()
                vector = np.ascontiguousarray(self.encoder([query]), dtype="float32")
                scores = np.empty(index.ntotal, dtype="float32")
                # FAISS's single-query kernel avoids competing OpenMP runtimes with
                # PyTorch on Windows. Apply the scope before ranking candidates.
                faiss.fvec_inner_products_ny(faiss.swig_ptr(scores), faiss.swig_ptr(vector),
                                             index.get_xb(), index.d, index.ntotal)
                eligible = np.asarray(positions, dtype="int64")
                best = eligible[np.argsort(-scores[eligible], kind="stable")[:limit]]
                ranked = [(rows[i]["id"], float(scores[i])) for i in best
                          if scores[i] >= minimum]
            return [dict(allowed[i], score=score) for i, score in ranked[:limit]]
