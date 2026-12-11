FROM rust:1-bookworm AS builder
WORKDIR /app
COPY Cargo.toml Cargo.lock ./
COPY src ./src
RUN cargo build --release --locked

FROM debian:bookworm-slim
RUN useradd --system --uid 10001 --create-home jchat
COPY --from=builder --chown=jchat:jchat /app/target/release/jchat-realtime /usr/local/bin/jchat-realtime
USER jchat
EXPOSE 9020
ENTRYPOINT ["jchat-realtime"]
