FROM python:3.11-slim
WORKDIR /app
RUN pip install --no-cache-dir torch==2.6.0 --index-url https://download.pytorch.org/whl/cpu
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && useradd --create-home rag
COPY app ./app
RUN mkdir /app/storage && chown rag:rag /app/storage
USER rag
ENV STORAGE_DIR=/app/storage HF_HOME=/app/storage/models \
    TIKTOKEN_CACHE_DIR=/app/storage/tokenizer PYTHONUNBUFFERED=1
VOLUME ["/app/storage"]
EXPOSE 8000
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--limit-concurrency", "32"]
