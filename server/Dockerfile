FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY source_feeds.py main.py catalog.py devices.py diagnostics.py groups.py movies.py updates.py subscriptions.py health.py dashboard.py ./
CMD ["uvicorn","main:create_app","--factory","--host","0.0.0.0","--no-access-log"]
