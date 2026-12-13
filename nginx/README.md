# Nginx

`jchat.conf` routes requests through one public origin:

- `/api/` to Quarkus on `127.0.0.1:9016`
- `/ws` to the Rust realtime gateway on `127.0.0.1:9020`

The Quarkus port is `9016` in this repository's
`backend/src/main/resources/application.properties`; change the upstream only
if the deployed backend uses a different port.

Include `jchat.conf` from Nginx's `http` context (for example, in
`conf.d/jchat.conf`); the `map` directive cannot go inside a `server` block.
The shown listener is plain HTTP on port `8080`. For public deployments, enable
TLS at Nginx or an upstream proxy and use HTTPS/WSS from clients. Keep ports
`9016` and `9020` inaccessible from the public internet.
