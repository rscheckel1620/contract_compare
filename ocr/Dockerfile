FROM python:3.12-slim
ARG OCR_MODEL_TIER=small
ENV PYTHONUNBUFFERED=1 PIP_DISABLE_PIP_VERSION_CHECK=1 OMP_NUM_THREADS=2 OPENBLAS_NUM_THREADS=2 HOME=/tmp OCR_MODEL_TIER=${OCR_MODEL_TIER}
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends libgomp1 libglib2.0-0 libgl1 && rm -rf /var/lib/apt/lists/*
COPY requirements.txt requirements.lock.txt ./
RUN pip install --no-cache-dir -r requirements.txt -c requirements.lock.txt
COPY download_models.py models.lock.json ./
RUN python download_models.py && pip freeze > /models/python-lock.txt
COPY server.py geometry.py .
USER 10001:10001
EXPOSE 8090
CMD ["python", "server.py"]
