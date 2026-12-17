# Multi-Arch (AMD64/ARM64) Single-Node Proxy Server
FROM mcr.microsoft.com/playwright/python:v1.66.0-jammy

WORKDIR /app
COPY server/requirements.txt /app/requirements.txt
RUN pip install --no-cache-dir -r /app/requirements.txt

COPY server/ /app/server/
COPY tools/ /app/tools/
COPY shared/ /app/shared/

ENV PYTHONUNBUFFERED=1
EXPOSE 8443

CMD ["python3", "-m", "server.main", "--host", "0.0.0.0", "--port", "8443"]
