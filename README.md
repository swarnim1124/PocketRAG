# PocketRAG

PocketRAG is an Android document assistant. Upload PDF, DOCX, and UTF-8 TXT files, select which documents a chat can use, and ask questions with expandable citations. Generate summaries, study notes, and quizzes or search the library by filename and passage. Conversation history and appearance preferences are stored on the device.

## Screenshots

These Compose previews use the sample documents and an illustrative cited response.

<p>
  <img src="docs/screenshots/home.png" alt="PocketRAG home" width="205" />
  <img src="docs/screenshots/library.png" alt="Document library" width="205" />
  <img src="docs/screenshots/chat.png" alt="Dark mode chat with a citation" width="205" />
  <img src="docs/screenshots/settings.png" alt="Appearance and backend settings" width="205" />
</p>

## Architecture

```mermaid
flowchart LR
    UI["Compose + Material 3"] --> VM["ViewModel + Flow"]
    VM --> R["Repository + Retrofit"]
    VM --> Room["Room conversation history"]
    R --> API["FastAPI bearer-protected API"]
    API --> Parser["PyMuPDF / python-docx"]
    Parser --> Split["LangChain token splitter"]
    Split --> Model["Sentence Transformers"]
    Model --> DB["SQLite metadata + vectors"]
    DB --> Index["Persistent FAISS index"]
    Index --> Prompt["LangChain prompt"]
    Prompt --> Gemini["Gemini"]
    Gemini --> Valid["Evidence ID and quote checks"]
    Valid --> API
```

Kotlin, Compose, Material 3, Hilt, Navigation Compose, Retrofit and Room power Android. Python, FastAPI, PyMuPDF, python-docx, SQLite, FAISS, LangChain, Sentence Transformers and Gemini power the backend.

Uploads are deduplicated by content hash, queued, and processed in the background. PDF page numbers are retained. LangChain splits text into approximately 500-token chunks with 100-token overlap. Normalized MiniLM embeddings are ranked by cosine similarity with a FAISS filter for selected documents. Chat uses up to five passages and twelve recent turns. The backend checks that a generated citation refers to a retrieved passage and that its quote appears inside that passage. It returns an abstention when retrieval or evidence validation fails. Summaries, notes, and quizzes use representative excerpts drawn from throughout the selected documents.

```text
android/app/       Compose, ViewModel, Retrofit, Room, Hilt and Android tests
backend/app/       API, schemas, parsers, storage and RAG
backend/tests/     API, retrieval, persistence and parser tests
backend/evaluate.py
samples/           Original sample documents and expected facts
```

## Run locally

Use Python 3.11 or 3.12. Install the dependencies from the backend directory.

```sh
python -m venv .venv
# macOS/Linux
source .venv/bin/activate
# Windows PowerShell
# .\.venv\Scripts\Activate.ps1
pip install -r requirements.txt
# Copy .env.example to .env and set the values below.
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

| Environment variable | Purpose |
| --- | --- |
| `POCKETRAG_TOKEN` | Shared backend access token. Generate one with `python -c "import secrets; print(secrets.token_urlsafe(32))"`. Enter the same token in Android Settings. |
| `GEMINI_API_KEY` | Server-side Gemini credential. |
| `GEMINI_MODEL` | Gemini model ID. Defaults to `gemini-3.8-flash`. |
| `STORAGE_DIR` | Directory for SQLite and FAISS. Defaults to `storage`. |
| `MIN_SIMILARITY` | Chat retrieval cutoff. Defaults to `0.28`. |

The first upload downloads the public MiniLM model and initializes the tokenizer. Passages and conversation context needed for generation are sent to Gemini. The token grants access to the whole workspace. Use a separate backend instance and token for each independent workspace.

### Android and APK

Open `android/` in Android Studio. Use a Gradle JVM running JDK 17 or 21, Gradle 8.9, Android SDK 35, and Build Tools 34.0.0. The app supports Android 8.0 and later. [Android Gradle Plugin compatibility](https://developer.android.com/build/releases/agp-8-7-0-release-notes#compatibility)

```sh
cd android
./gradlew :app:assembleDebug :app:testDebugUnitTest
# Windows: .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. For a signed release, use **Build → Generate Signed Bundle / APK** in Android Studio. Release builds require HTTPS.

- **Android Studio emulator** — In Settings, use `http://10.0.2.2:8000/`.
- **Physical device over USB** — Run `adb reverse tcp:8000 tcp:8000`, then use `http://127.0.0.1:8000/` with the debug APK.
- **Physical device over Wi-Fi** — On a trusted network, run Uvicorn with `--host 0.0.0.0`, allow inbound TCP 8000 on the private network, and use `http://<computer-LAN-IP>:8000/` with the debug APK.
- **Hosted service** — Enter its public HTTPS base URL.

Choose **Test and save connection**, upload a file from `samples/`, and wait for **Ready**. Check one or more documents in Library and open Chat.

## Usage example

Upload the included `samples/field-guide.txt` and select it in Library. Open Chat and ask **When does Cedar Field Station open to visitors?** The source passage gives **June 14**. Tap the citation card to read the passage. Use **Summarize** or **Create study notes** for a longer overview.

## API

Open `/docs` for interactive schemas. Send `Authorization: Bearer <POCKETRAG_TOKEN>` for all endpoints except `/health`.

| Method | Path | Request |
| --- | --- | --- |
| GET | `/health` | Liveness |
| POST | `/documents/upload` | Multipart field `file`. Returns 202 and document status. |
| GET | `/documents` | List workspace documents |
| GET | `/documents/{id}` | Read details and processing progress |
| PATCH | `/documents/{id}` | JSON with `name` |
| DELETE | `/documents/{id}` | Delete the document and its vectors |
| POST | `/chat` | JSON with `document_ids`, `question`, and optional `history` of role/text pairs |
| POST | `/summarize` | JSON with `document_ids` |
| POST | `/notes` | JSON with `document_ids` |
| POST | `/quiz` | JSON with `document_ids` |
| POST | `/search` | JSON with `question` and optional `document_ids` |

## Tests and evaluation

```sh
cd backend
pip install -r requirements-dev.txt
python -m pytest -q
python evaluate.py --retrieval-only
python evaluate.py
```

Offline tests inject deterministic encoder and generator functions while exercising real file parsers, SQLite and FAISS. The live sample evaluation reports expected facts in retrieved passages and answers, plus citation accuracy. Expected-fact matching is a limited faithfulness metric. Verify broader entailment with human-reviewed examples.

## Docker deployment

```sh
cd backend
docker build -t pocketrag .
docker volume create pocketrag-data
docker run --rm --env-file .env -e STORAGE_DIR=/app/storage \
  -v pocketrag-data:/app/storage -p 127.0.0.1:8000:8000 pocketrag
```

Terminate TLS at a reverse proxy and route to port 8000. Set an HTTP request body cap of 22 MiB and a timeout of at least 90 seconds. Run one backend worker per storage volume, keep the volume private, and back up SQLite. FAISS can be regenerated from SQLite when needed. The process marks interrupted uploads failed at restart. Re-upload the same file to retry.

## Limits and future work

PDF ingestion requires a searchable text layer. DOCX and TXT citations omit page numbers. Citation validation checks provenance and quoted text, while semantic entailment remains model-dependent. Summary coverage depends on sampled passages. Future work includes OCR, stronger evaluation, per-user authentication, and a durable distributed processing queue.
