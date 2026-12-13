# fcm-notify Python バックエンド（ビルドコンテキストは fcm-notify/）
FROM python:3.13-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 FRONTEND_DIR=/app/frontend DATA_DIR=/data
WORKDIR /app
COPY python/requirements.txt ./
RUN pip install --no-cache-dir -r requirements.txt
COPY python/app ./app
COPY frontend ./frontend
RUN useradd --system --uid 10001 app && mkdir -p /data && chown app /data
USER app
EXPOSE 8080
CMD ["sh", "-c", "exec uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-8080} --proxy-headers --no-access-log"]
