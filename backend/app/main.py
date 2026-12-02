import os
import re
from pathlib import Path
from secrets import compare_digest

from dotenv import load_dotenv
from fastapi import APIRouter, BackgroundTasks, Depends, FastAPI, File, Header, HTTPException, Request, UploadFile
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from .parsers import MAX_FILE
from .rag import ProviderError, encode, generate, grounded
from .schemas import Answer, Chat, Document, Rename, Search, Selection, Source
from .store import Store

load_dotenv()


def filename(raw):
    leaf = raw.replace("\\", "/").rsplit("/", 1)[-1]
    leaf = re.sub(r'[\x00-\x1f\x7f<>:"|?*]', "_", leaf).strip(" .")
    if not leaf or len(leaf) > 180:
        raise ValueError("Use a filename between 1 and 180 characters.")
    return leaf


def create_app(root=None, token=None, encoder=encode, generator=generate):
    secret = token if token is not None else os.getenv("POCKETRAG_TOKEN", "")
    store = Store(Path(root or os.getenv("STORAGE_DIR", "storage")), encoder)
    api = FastAPI(title="PocketRAG", version="1.0")
    api.state.store = store

    def authorize(authorization: str = Header(default="")):
        if not secret:
            raise HTTPException(503, "Set POCKETRAG_TOKEN on the backend.")
        expected = f"Bearer {secret}".encode()
        if not compare_digest(authorization.encode(), expected):
            raise HTTPException(401, "Invalid access token.", headers={"WWW-Authenticate": "Bearer"})

    def error(status, message):
        return JSONResponse({"detail": message}, status_code=status)

    @api.middleware("http")
    async def check_upload_headers(request: Request, next_handler):
        if request.method == "POST" and request.url.path.rstrip("/") == "/documents/upload":
            try:
                authorize(request.headers.get("authorization", ""))
            except HTTPException as exc:
                return JSONResponse({"detail": exc.detail}, status_code=exc.status_code,
                                    headers=exc.headers)
            length = request.headers.get("content-length", "")
            if not length.isdecimal():
                return error(411, "Upload requests require a Content-Length header.")
            if int(length) > MAX_FILE + 128 * 1024:
                return error(413, "Files may be up to 20 MiB.")
        return await next_handler(request)

    @api.exception_handler(KeyError)
    async def missing(_, exc):
        return error(404, "Document not found.")

    @api.exception_handler(ValueError)
    async def invalid(_, exc):
        return error(400, str(exc))

    @api.exception_handler(RequestValidationError)
    async def rejected(_, exc):
        return error(422, "Check the required fields and their allowed sizes.")

    @api.exception_handler(ProviderError)
    async def provider(_, exc):
        return error(502, str(exc))

    @api.get("/health")
    def health():
        return {"status": "ok"}

    protected = APIRouter(dependencies=[Depends(authorize)])

    @protected.post("/documents/upload", response_model=Document, status_code=202)
    def upload(background: BackgroundTasks, file: UploadFile = File(...)):
        name = filename(file.filename or "")
        kind = Path(name).suffix.lower().lstrip(".")
        if kind not in {"txt", "pdf", "docx"}:
            raise HTTPException(415, "Choose a PDF, DOCX or TXT document.")
        data = file.file.read(MAX_FILE + 1)
        if len(data) > MAX_FILE:
            raise HTTPException(413, "Files may be up to 20 MiB.")
        if not data:
            raise HTTPException(422, "The document is empty.")
        document_id, process = store.upload(name, kind, data)
        if process:
            background.add_task(store.process, document_id)
        return store.get(document_id)

    @protected.get("/documents", response_model=list[Document])
    def documents():
        return store.documents()

    @protected.get("/documents/{document_id}", response_model=Document)
    def document(document_id: str):
        return store.get(document_id)

    @protected.patch("/documents/{document_id}", response_model=Document)
    def rename(document_id: str, payload: Rename):
        return store.rename(document_id, filename(payload.name))

    @protected.delete("/documents/{document_id}", status_code=204)
    def delete(document_id: str):
        store.delete(document_id)

    def sources_for(selection, query=None, limit=5, minimum=0.0):
        return store.sources(selection.document_ids, query, limit, minimum)

    @protected.post("/chat", response_model=Answer)
    def chat(payload: Chat):
        history = [turn.model_dump() for turn in payload.history]
        previous_question = next((turn.text for turn in reversed(payload.history) if turn.role == "user"), "")
        rows = sources_for(payload, payload.question, minimum=float(os.getenv("MIN_SIMILARITY", "0.28")))
        if previous_question and len(payload.question.split()) <= 12:
            contextual = sources_for(payload, f"{payload.question} {previous_question}",
                                     minimum=float(os.getenv("MIN_SIMILARITY", "0.28")))
            rows = list({row["id"]: row for row in contextual + rows}.values())[:5]
        return grounded(rows, payload.question, history, generator)

    def synthesize(payload, task):
        rows = sources_for(payload, limit=20)
        return grounded(rows, task, [], generator)

    @protected.post("/summarize", response_model=Answer)
    def summarize(payload: Selection):
        return synthesize(payload, "Summarize the provided document excerpts and highlight key points.")

    @protected.post("/notes", response_model=Answer)
    def notes(payload: Selection):
        return synthesize(payload, "Create study notes with definitions, concepts and key points.")

    @protected.post("/quiz", response_model=Answer)
    def quiz(payload: Selection):
        return synthesize(payload, "Write up to five study questions with answers.")

    @protected.post("/search", response_model=list[Source])
    def search(payload: Search):
        return [Source(**row, excerpt=row["text"][:360])
                for row in sources_for(payload, payload.question, minimum=0.15)]

    api.include_router(protected)
    return api


app = create_app()
