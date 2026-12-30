FROM eclipse-temurin:25-jdk-jammy AS build
WORKDIR /app
COPY src ./src
RUN mkdir -p build && javac -d build src/warrantypro/*.java

FROM eclipse-temurin:25-jre-jammy
RUN apt-get update \
    && apt-get install -y --no-install-recommends sqlite3 tesseract-ocr tesseract-ocr-eng poppler-utils ca-certificates curl \
    && rm -rf /var/lib/apt/lists/* \
    && tesseract --list-langs \
    && command -v pdftotext && command -v pdftoppm
WORKDIR /app
COPY --from=build /app/build ./build
COPY public ./public
COPY migrations ./migrations
COPY scripts ./scripts
RUN mkdir -p /app/data
ENV APP_ENV=production \
    HOST=0.0.0.0 \
    PORT=8080 \
    TRUST_PROXY_HEADERS=true \
    COOKIE_SECURE=true \
    SQLITE_DB_PATH=/app/data/warrantypro.db \
    STORAGE_LOCAL_ROOT=/app/data \
    OCR_TESSERACT_PATH=/usr/bin/tesseract \
    OCR_PDFTOPPM_PATH=/usr/bin/pdftoppm \
    OCR_PDFTOTEXT_PATH=/usr/bin/pdftotext
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
  CMD curl -fsS http://127.0.0.1:${PORT}/api/health || exit 1
CMD ["java", "-cp", "build", "warrantypro.Main", "serve"]
