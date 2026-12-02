from io import BytesIO

import numpy as np
import pymupdf
import pytest
from docx import Document
from fastapi.testclient import TestClient

from app.main import create_app
from app.parsers import chunks
from app.rag import Claim, Generated

AUTH = {"Authorization": "Bearer test-only"}


def encode(values):
    result = []
    for value in values:
        vector = np.zeros(384, dtype="float32")
        words = value.lower()
        vector[0] = "cedar" in words
        vector[1] = "maple" in words
        vector[2] = "whale" in words
        if not vector.any():
            vector[3] = 1
        result.append(vector / np.linalg.norm(vector))
    return np.stack(result)


def generate(question, history, evidence):
    row = evidence[0]
    return Generated(claims=[Claim(text=row["text"], evidence_id=row["id"], quote=row["text"])])


@pytest.fixture
def client(tmp_path):
    with TestClient(create_app(tmp_path, "test-only", encode, generate), headers=AUTH) as client:
        yield client


def upload(client, name, data):
    response = client.post("/documents/upload", files={"file": (name, data)})
    assert response.status_code == 202, response.text
    return response.json()["id"]


def test_document_lifecycle(client):
    doc_id = upload(client, "cedar.txt", b"Cedar field station opens in June.")
    assert client.get(f"/documents/{doc_id}").json()["progress"] == 100
    assert upload(client, "duplicate.txt", b"Cedar field station opens in June.") == doc_id
    assert client.patch(f"/documents/{doc_id}", json={"name": "Field guide"}).json()["name"] == "Field guide"
    result = client.post("/chat", json={"document_ids": [doc_id], "question": "When does Cedar open?"}).json()
    assert result["found"] and result["sources"][0]["name"] == "Field guide"
    assert client.delete(f"/documents/{doc_id}").status_code == 204
    assert client.get(f"/documents/{doc_id}").status_code == 404
    assert client.post("/search", json={"question": "cedar"}).json() == []


def test_scope_and_abstention(client):
    cedar = upload(client, "cedar.txt", b"Cedar has a greenhouse.")
    maple = upload(client, "maple.txt", b"Maple has a library.")
    assert client.post("/search", json={"question": "Cedar"}).json()[0]["document_id"] == cedar
    assert not client.post("/chat", json={"document_ids": [maple], "question": "Cedar"}).json()["found"]
    assert not client.post("/chat", json={"document_ids": [cedar], "question": "Whale"}).json()["found"]
    for endpoint in ("summarize", "notes", "quiz"):
        assert client.post(f"/{endpoint}", json={"document_ids": [maple]}).json()["found"]


def test_access_and_validation(client):
    assert client.get("/health", headers={"Authorization": ""}).status_code == 200
    assert client.get("/documents", headers={"Authorization": ""}).status_code == 401
    assert client.post("/documents/upload", files={"file": ("bad.exe", b"text")}).status_code == 415
    doc_id = upload(client, "bad.pdf", b"not pdf")
    assert client.get(f"/documents/{doc_id}").json()["status"] == "failed"
    assert client.post("/chat", json={"document_ids": [], "question": ""}).status_code == 422


def test_persistence_and_citation_validation(tmp_path):
    with TestClient(create_app(tmp_path, "test-only", encode, generate), headers=AUTH) as first:
        doc_id = upload(first, "persist.txt", b"Cedar opens in June.")
    assert (tmp_path / "chunks.faiss").exists()

    def invalid_generator(question, history, evidence):
        return Generated(claims=[
            Claim(text="Wrong ID", evidence_id=-1, quote="Cedar opens in June."),
            Claim(text="Wrong quote", evidence_id=evidence[0]["id"], quote="Cedar opens in May."),
        ])

    with TestClient(create_app(tmp_path, "test-only", encode, invalid_generator), headers=AUTH) as second:
        assert second.post("/search", json={"question": "Cedar"}).json()[0]["document_id"] == doc_id
        result = second.post("/chat", json={"document_ids": [doc_id], "question": "Cedar"}).json()
        assert not result["found"] and not result["sources"]


def test_parsers_and_chunk_budget():
    with pymupdf.open() as pdf:
        pdf.new_page().insert_text((72, 72), "First page text")
        pdf.new_page().insert_text((72, 72), "Second page text")
        assert chunks(pdf.tobytes(), "pdf") == [(1, "First page text"), (2, "Second page text")]
    doc = Document()
    doc.add_paragraph("Cedar opens in June.")
    stream = BytesIO()
    doc.save(stream)
    assert chunks(stream.getvalue(), "docx") == [(None, "Cedar opens in June.")]
    assert len(chunks(b"Cedar is open. " * 400, "txt")) > 1
    with pytest.raises(ValueError, match="No searchable"):
        chunks(b"  ", "txt")
