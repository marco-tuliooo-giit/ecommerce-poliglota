from fastapi import FastAPI, HTTPException
from pydantic import BaseModel
from sentence_transformers import SentenceTransformer

app = FastAPI()
model = SentenceTransformer("sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2")

class Texts(BaseModel):
    texts: list[str]

@app.get("/health")
def health():
    return {"status": "ok", "dimensions": model.get_sentence_embedding_dimension()}


@app.post("/embed")
def embed(request: Texts):
    if not 1 <= len(request.texts) <= 64 or any(not t.strip() or len(t) > 4000 for t in request.texts):
        raise HTTPException(400, "Envie entre 1 e 64 textos válidos.")
    values = model.encode(request.texts, normalize_embeddings=True)
    return {"vectors": values.tolist()}
