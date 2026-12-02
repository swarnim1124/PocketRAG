"""Run from backend/ with a real model and Gemini credentials."""
import argparse
import json
from pathlib import Path
from tempfile import TemporaryDirectory

from fastapi.testclient import TestClient

from app.main import create_app

samples = Path(__file__).resolve().parents[1] / "samples"


def run(retrieval_only):
    cases = json.loads((samples / "questions.json").read_text())
    counts = {"retrieval_relevance": 0, "answer_expected_fact": 0, "citation_accuracy": 0}
    with TemporaryDirectory() as storage, TestClient(
        create_app(storage, "local-eval"), headers={"Authorization": "Bearer local-eval"}
    ) as api:
        ids = {}
        for case in cases:
            name = case["file"]
            if name not in ids:
                response = api.post("/documents/upload", files={"file": (name, (samples / name).read_bytes())})
                response.raise_for_status()
                ids[name] = response.json()["id"]
                document = api.get(f"/documents/{ids[name]}").json()
                if document["status"] != "ready":
                    raise RuntimeError(document)
            payload = {"question": case["question"], "document_ids": [ids[name]]}
            expected = case["expected"].lower()
            result = api.post("/search", json=payload)
            result.raise_for_status()
            counts["retrieval_relevance"] += any(expected in row["excerpt"].lower() for row in result.json())
            if retrieval_only:
                continue
            result = api.post("/chat", json=payload)
            result.raise_for_status()
            answer = result.json()
            counts["answer_expected_fact"] += expected in answer["answer"].lower()
            actual = (samples / name).read_text().lower()
            normalized = " ".join(actual.split())
            counts["citation_accuracy"] += bool(answer["sources"]) and all(
                source["document_id"] == ids[name] and source["excerpt"].lower() in normalized
                for source in answer["sources"]
            )
    if retrieval_only:
        counts = {"retrieval_relevance": counts["retrieval_relevance"]}
    print(json.dumps({key: value / len(cases) for key, value in counts.items()}, indent=2))


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("--retrieval-only", action="store_true")
    run(args.parse_args().retrieval_only)
