from io import BytesIO
from zipfile import ZipFile

import pymupdf
from docx import Document
from langchain_text_splitters import RecursiveCharacterTextSplitter

MAX_FILE = 20 * 1024 * 1024
MAX_TEXT = 2_000_000


def extract(data: bytes, kind: str):
    if kind == "pdf":
        if not data.startswith(b"%PDF-"):
            raise ValueError("Invalid PDF header")
        with pymupdf.open(stream=data, filetype="pdf") as pdf:
            if pdf.needs_pass or len(pdf) > 1000:
                raise ValueError("PDF is encrypted or exceeds 1,000 pages")
            for page in pdf:
                yield page.number + 1, page.get_text()
    elif kind == "docx":
        with ZipFile(BytesIO(data)) as archive:
            files = archive.infolist()
            if len(files) > 3000 or sum(item.file_size for item in files) > 64 * 1024**2:
                raise ValueError("DOCX archive exceeds extraction limits")
            if "word/document.xml" not in archive.namelist():
                raise ValueError("Invalid DOCX archive")
        doc = Document(BytesIO(data))
        text = [p.text for p in doc.paragraphs]
        text.extend(" | ".join(cell.text for cell in row.cells)
                    for table in doc.tables for row in table.rows)
        yield None, "\n".join(text)
    else:
        text = data.decode("utf-8-sig")
        if "\x00" in text:
            raise ValueError("TXT must contain UTF-8 text")
        yield None, text


def chunks(data: bytes, kind: str):
    splitter = RecursiveCharacterTextSplitter.from_tiktoken_encoder(
        chunk_size=500, chunk_overlap=100, encoding_name="cl100k_base"
    )
    result = []
    total = 0
    for page, text in extract(data, kind):
        total += len(text)
        if total > MAX_TEXT:
            raise ValueError("Document exceeds the text extraction limit")
        result.extend((page, chunk) for chunk in splitter.split_text(text))
    if not result:
        raise ValueError("No searchable text found. Scanned PDFs require OCR first.")
    return result
