FROM python:3.11-slim
WORKDIR /app
ENV HF_HOME=/models PYTHONUNBUFFERED=1
RUN pip install --no-cache-dir torch==2.5.1 --index-url https://download.pytorch.org/whl/cpu && \
    pip install --no-cache-dir sentence-transformers==3.4.1 transformers==4.48.3 fastapi==0.115.8 uvicorn==0.34.0
RUN python -c "from sentence_transformers import SentenceTransformer; SentenceTransformer('sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2')"
COPY app.py .
EXPOSE 8000

CMD ["uvicorn","app:app","--host","0.0.0.0","--port","8000"]
