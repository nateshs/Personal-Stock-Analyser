FROM python:3.11-slim

WORKDIR /app

# Install dependencies first (layer cache)
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

# Pre-download the FinBERT model weights at build time
# so startup is instant (model is ~438 MB)
RUN python -c "from transformers import pipeline; pipeline('text-classification', model='ProsusAI/finbert')"

COPY app.py .

EXPOSE 5001

ENV PORT=5001

CMD ["python", "app.py"]
