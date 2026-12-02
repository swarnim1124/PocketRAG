from typing import Literal
from pydantic import BaseModel, Field, field_validator


class Selection(BaseModel):
    document_ids: list[str] = Field(min_length=1, max_length=50)


class Turn(BaseModel):
    role: Literal["user", "assistant"]
    text: str = Field(max_length=12000)


class Chat(Selection):
    question: str = Field(min_length=1, max_length=4000)
    history: list[Turn] = Field(default_factory=list, max_length=12)

    @field_validator("question")
    @classmethod
    def nonblank(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("Enter a question")
        return value.strip()


class Search(Chat):
    document_ids: list[str] = Field(default_factory=list, max_length=50)


class Rename(BaseModel):
    name: str = Field(min_length=1, max_length=180)


class Document(BaseModel):
    id: str
    name: str
    file_type: str
    size: int
    uploaded_at: str
    status: Literal["queued", "processing", "ready", "failed"]
    progress: int
    error: str | None = None


class Source(BaseModel):
    id: int
    document_id: str
    name: str
    page: int | None = None
    excerpt: str
    score: float | None = None


class Answer(BaseModel):
    answer: str
    sources: list[Source]
    found: bool
