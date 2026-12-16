# syntax=docker/dockerfile:1

# Audio analysis service of Music Manager (moods, tempo, genres from the audio), see analyzer.py.
FROM python:3.11-slim AS models
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates && rm -rf /var/lib/apt/lists/*
WORKDIR /models
COPY models.sha256 .
# The Essentia models (CC BY-NC-SA 4.0, https://essentia.upf.edu/models.html), checked against pinned checksums.
RUN set -e; while read -r sum rel; do \
        curl -fsSL --retry 3 --connect-timeout 30 --max-time 600 -o "$(basename "$rel")" "https://essentia.upf.edu/models/$rel" || exit 1; \
        echo "$sum  $(basename "$rel")" | sha256sum -c - || exit 1; \
    done < models.sha256; rm models.sha256

FROM python:3.11-slim
RUN pip install --no-cache-dir --root-user-action=ignore essentia-tensorflow==2.1b6.dev1389 numpy==2.4.6
COPY --from=models /models /models
COPY analyzer.py /app/analyzer.py
ENV ANALYZER_MODELS=/models ANALYZER_PORT=8090 TF_CPP_MIN_LOG_LEVEL=2 PYTHONUNBUFFERED=1
USER 65534:65534
EXPOSE 8090
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
    CMD ["python", "-c", "import os, urllib.request; urllib.request.urlopen('http://127.0.0.1:' + os.environ.get('ANALYZER_PORT', '8090') + '/health', timeout=5)"]
CMD ["python", "-I", "/app/analyzer.py"]
