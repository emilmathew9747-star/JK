FROM python:3.12-slim

ENV PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY . .

EXPOSE 8080
CMD ["sh", "-c", "(while true; do python agent.py start; echo 'KALL agent exited, restarting in 5s...'; sleep 5; done) & exec python token_server.py"]
