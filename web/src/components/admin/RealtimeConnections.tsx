"use client";

import {
  Activity,
  Check,
  CircleAlert,
  Clock3,
  Copy,
  LoaderCircle,
  Radio,
  RefreshCw,
  Search,
  Server,
  Smartphone,
  Users,
  X,
} from "lucide-react";
import { useEffect, useMemo, useState } from "react";

type RealtimeConnection = {
  connectionId: string;
  userId: string | null;
  username: string | null;
  identityId: string;
  identityRef: string | null;
  deviceId: string;
  deviceName: string | null;
  sessionId: string | null;
  jti: string | null;
  platform: string | null;
  connectedAt: number;
  lastActivityAt: number;
  state: "CONNECTED";
};

type ConnectionSummary = {
  activeConnections: number;
  uniqueUsers: number;
  connectedDevices: number;
  activeSessions: number;
};

type ConnectionsResponse = {
  instanceId: string;
  observedAt: number;
  summary: ConnectionSummary;
  connections: RealtimeConnection[];
};

type GatewayStatus = {
  status: string;
  instanceId: string;
  activeConnections: number;
  observedAt: number;
};

type ConnectionState = "checking" | "connected" | "disconnected";

type HttpResponseResult = { response: Response; body: unknown; rawBody: string };
type JsonFetchResult = HttpResponseResult | { error: Error; rawBody: string };

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

function nullableString(value: unknown): value is string | null {
  return value === null || typeof value === "string";
}

function isConnection(value: unknown): value is RealtimeConnection {
  return (
    isRecord(value) &&
    typeof value.connectionId === "string" &&
    nullableString(value.userId) &&
    nullableString(value.username) &&
    typeof value.identityId === "string" &&
    nullableString(value.identityRef) &&
    typeof value.deviceId === "string" &&
    nullableString(value.deviceName) &&
    nullableString(value.sessionId) &&
    nullableString(value.jti) &&
    nullableString(value.platform) &&
    typeof value.connectedAt === "number" &&
    Number.isSafeInteger(value.connectedAt) &&
    typeof value.lastActivityAt === "number" &&
    Number.isSafeInteger(value.lastActivityAt) &&
    value.state === "CONNECTED"
  );
}

function isConnectionsResponse(value: unknown): value is ConnectionsResponse {
  return (
    isRecord(value) &&
    typeof value.instanceId === "string" &&
    typeof value.observedAt === "number" &&
    Number.isSafeInteger(value.observedAt) &&
    isRecord(value.summary) &&
    typeof value.summary.activeConnections === "number" &&
    Number.isSafeInteger(value.summary.activeConnections) &&
    typeof value.summary.uniqueUsers === "number" &&
    Number.isSafeInteger(value.summary.uniqueUsers) &&
    typeof value.summary.connectedDevices === "number" &&
    Number.isSafeInteger(value.summary.connectedDevices) &&
    typeof value.summary.activeSessions === "number" &&
    Number.isSafeInteger(value.summary.activeSessions) &&
    Array.isArray(value.connections) &&
    value.connections.every(isConnection)
  );
}

function isGatewayStatus(value: unknown): value is GatewayStatus {
  return (
    isRecord(value) &&
    typeof value.status === "string" &&
    typeof value.instanceId === "string" &&
    typeof value.activeConnections === "number" &&
    Number.isSafeInteger(value.activeConnections) &&
    typeof value.observedAt === "number" &&
    Number.isSafeInteger(value.observedAt)
  );
}

function parseResponseBody(rawBody: string): unknown {
  if (!rawBody) return null;
  try {
    return JSON.parse(rawBody) as unknown;
  } catch (error) {
    if (error instanceof SyntaxError) {
      return rawBody;
    }
    throw error;
  }
}

function responseError(result: JsonFetchResult): string {
  if ("error" in result) return result.rawBody;
  const status = `HTTP ${result.response.status} ${result.response.statusText}`.trim();
  return result.rawBody ? `${status}\n${result.rawBody}` : status;
}

async function fetchJson(path: string): Promise<JsonFetchResult> {
  try {
    const response = await fetch(path, {
      cache: "no-store",
      credentials: "same-origin",
      signal: AbortSignal.timeout(8_000),
    });
    const rawBody = await response.text();
    return { response, body: parseResponseBody(rawBody), rawBody };
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    return {
      error: error instanceof Error ? error : new Error(message),
      rawBody: message,
    };
  }
}

function copyWithSelection(text: string): boolean {
  const textarea = document.createElement("textarea");
  textarea.value = text;
  textarea.setAttribute("readonly", "");
  textarea.style.position = "fixed";
  textarea.style.opacity = "0";
  document.body.appendChild(textarea);
  textarea.select();
  try {
    return document.execCommand("copy");
  } finally {
    textarea.remove();
  }
}

function display(value: string | null) {
  return value?.trim() || "No disponible";
}

function formatDate(timestamp: number | null) {
  if (timestamp === null) return "No disponible";
  return new Intl.DateTimeFormat("es", {
    dateStyle: "medium",
    timeStyle: "medium",
  }).format(new Date(timestamp));
}

function platformLabel(platform: string | null) {
  if (!platform) return "Desconocida";
  const labels: Record<string, string> = {
    ANDROID: "Android",
    IOS: "iOS",
    WEB: "Web",
    DESKTOP: "Desktop",
    WINDOWS: "Windows",
    MACOS: "macOS",
    LINUX: "Linux",
  };
  return labels[platform.toUpperCase()] ?? platform;
}

function matches(value: string | null, query: string) {
  return (value ?? "").toLocaleLowerCase().includes(query.trim().toLocaleLowerCase());
}

function SummaryCard({
  icon: Icon,
  label,
  value,
  detail,
}: {
  icon: typeof Activity;
  label: string;
  value: number;
  detail: string;
}) {
  return (
    <article className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm dark:border-[#26343b] dark:bg-[#111b21]">
      <div className="flex items-start justify-between gap-3">
        <div>
          <p className="text-sm font-medium text-slate-500 dark:text-[#aebac1]">{label}</p>
          <p className="mt-2 text-3xl font-semibold tracking-tight text-slate-950 dark:text-white">
            {value}
          </p>
        </div>
        <span className="rounded-xl bg-indigo-50 p-2.5 text-indigo-600 dark:bg-[#202c33] dark:text-[#00a884]">
          <Icon aria-hidden="true" className="size-5" />
        </span>
      </div>
      <p className="mt-3 text-xs text-slate-500 dark:text-[#8696a0]">{detail}</p>
    </article>
  );
}

function DetailField({ label, value }: { label: string; value: string }) {
  return (
    <div className="min-w-0 border-b border-slate-100 py-3 last:border-0 dark:border-[#26343b]">
      <dt className="text-xs font-medium uppercase tracking-wide text-slate-500 dark:text-[#8696a0]">
        {label}
      </dt>
      <dd className="mt-1 break-all text-sm text-slate-900 dark:text-[#e9edef]">{value}</dd>
    </div>
  );
}

function ConnectionIndicator({
  label,
  state,
  icon: Icon,
  detail,
}: {
  label: string;
  state: ConnectionState;
  icon: typeof Server;
  detail: string;
}) {
  const stateLabel =
    state === "connected"
      ? "Conectado"
      : state === "disconnected"
        ? "Sin conexión"
        : "Comprobando";
  const stateClass =
    state === "connected"
      ? "border-emerald-200 bg-emerald-50 text-emerald-700 dark:border-emerald-900/70 dark:bg-emerald-950/30 dark:text-emerald-300"
      : state === "disconnected"
        ? "border-rose-200 bg-rose-50 text-rose-700 dark:border-rose-900/70 dark:bg-rose-950/30 dark:text-rose-300"
        : "border-slate-200 bg-slate-50 text-slate-600 dark:border-[#34434a] dark:bg-[#202c33] dark:text-[#aebac1]";

  return (
    <div
      aria-label={`${label}: ${stateLabel}. ${detail}`}
      className={`inline-flex items-center gap-2 rounded-xl border px-3 py-2 text-sm ${stateClass}`}
      role="status"
      title={detail}
    >
      <Icon aria-hidden="true" className="size-4 shrink-0" />
      <span className="font-medium">{label}</span>
      <span aria-hidden="true" className="text-xs">
        {stateLabel}
      </span>
    </div>
  );
}

export function RealtimeConnections() {
  const [data, setData] = useState<ConnectionsResponse | null>(null);
  const [gateway, setGateway] = useState<GatewayStatus | null>(null);
  const [backendConnection, setBackendConnection] =
    useState<ConnectionState>("checking");
  const [gatewayConnection, setGatewayConnection] =
    useState<ConnectionState>("checking");
  const [gatewayError, setGatewayError] = useState("");
  const [copyFeedback, setCopyFeedback] = useState<{ error: string; message: string } | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [isRefreshing, setIsRefreshing] = useState(false);
  const [errorMessage, setErrorMessage] = useState("");
  const [refreshSignal, setRefreshSignal] = useState(0);
  const [search, setSearch] = useState("");
  const [platform, setPlatform] = useState("all");
  const [deviceFilter, setDeviceFilter] = useState("");
  const [sessionFilter, setSessionFilter] = useState("");
  const [sortOrder, setSortOrder] = useState<"newest" | "oldest">("newest");
  const [selectedConnection, setSelectedConnection] = useState<RealtimeConnection | null>(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState("");

  useEffect(() => {
    let active = true;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let loading = false;

    async function refresh() {
      if (loading) return;
      loading = true;
      setIsRefreshing(true);
      try {
        const [backendResult, connectionsResult, statusResult] = await Promise.all([
          fetchJson("/api/status"),
          fetchJson("/api/admin/realtime/connections"),
          fetchJson("/api/admin/realtime/status"),
        ]);

        const backendConnected =
          "response" in backendResult &&
          backendResult.response.ok &&
          isRecord(backendResult.body) &&
          backendResult.body.connected === true;
        const gatewayStatusAvailable =
          "response" in statusResult &&
          statusResult.response.ok &&
          isGatewayStatus(statusResult.body);
        const connectionsAvailable =
          "response" in connectionsResult &&
          connectionsResult.response.ok &&
          isConnectionsResponse(connectionsResult.body);
        const gatewayConnected = gatewayStatusAvailable && connectionsAvailable;
        const nextGatewayError = gatewayConnected
          ? ""
          : gatewayStatusAvailable
            ? responseError(connectionsResult)
            : responseError(statusResult);
        if (active) {
          setBackendConnection(
            backendConnected ? "connected" : "disconnected",
          );
          setGatewayConnection(
            gatewayConnected ? "connected" : "disconnected",
          );
          setGateway(
            gatewayConnected && "response" in statusResult &&
              isGatewayStatus(statusResult.body)
              ? statusResult.body
              : null,
          );
          setGatewayError(nextGatewayError);
        }

        if ("error" in statusResult) {
          throw statusResult.error;
        }
        if (!gatewayStatusAvailable) {
          throw new Error(nextGatewayError);
        }
        if ("error" in connectionsResult) {
          throw connectionsResult.error;
        }
        if (
          !connectionsResult.response.ok ||
          !isConnectionsResponse(connectionsResult.body)
        ) {
          throw new Error(responseError(connectionsResult));
        }
        if (active) {
          setData(connectionsResult.body);
          setErrorMessage("");
        }
      } catch (error) {
        if (active) {
          setErrorMessage(
            error instanceof Error
              ? error.message
              : String(error),
          );
        }
      } finally {
        loading = false;
        if (active) {
          setIsLoading(false);
          setIsRefreshing(false);
          timer = setTimeout(() => void refresh(), 5_000);
        }
      }
    }

    void refresh();
    return () => {
      active = false;
      if (timer) clearTimeout(timer);
    };
  }, [refreshSignal]);

  const visibleConnections = useMemo(() => {
    const query = search.trim().toLocaleLowerCase();
    return [...(data?.connections ?? [])]
      .filter((connection) => {
        const matchesSearch =
          !query ||
          [connection.username, connection.userId, connection.identityId, connection.identityRef]
            .some((value) => matches(value, query));
        const matchesPlatform =
          platform === "all" || (connection.platform ?? "UNKNOWN") === platform;
        const matchesDevice =
          !deviceFilter.trim() ||
          matches(connection.deviceId, deviceFilter) ||
          matches(connection.deviceName, deviceFilter);
        const matchesSession = matches(connection.sessionId, sessionFilter);
        return matchesSearch && matchesPlatform && matchesDevice && matchesSession;
      })
      .sort((left, right) =>
        sortOrder === "newest"
          ? right.connectedAt - left.connectedAt
          : left.connectedAt - right.connectedAt,
      );
  }, [data, deviceFilter, platform, search, sessionFilter, sortOrder]);

  const platforms = useMemo(
    () => [...new Set((data?.connections ?? []).map((connection) => connection.platform ?? "UNKNOWN"))].sort(),
    [data],
  );

  async function copyGatewayError() {
    try {
      await navigator.clipboard.writeText(gatewayError);
    } catch (clipboardError) {
      try {
        if (!copyWithSelection(gatewayError)) throw clipboardError;
      } catch (copyError) {
        setCopyFeedback({
          error: gatewayError,
          message: copyError instanceof Error ? copyError.message : String(copyError),
        });
        return;
      }
    }
    setCopyFeedback({ error: gatewayError, message: "" });
  }

  async function showDetails(connectionId: string) {
    setSelectedConnection(null);
    setDetailLoading(true);
    setDetailError("");
    try {
      const response = await fetch(
        `/api/admin/realtime/connections/${encodeURIComponent(connectionId)}`,
        {
          cache: "no-store",
          credentials: "same-origin",
          signal: AbortSignal.timeout(8_000),
        },
      );
      const rawBody = await response.text();
      const result: HttpResponseResult = {
        response,
        body: parseResponseBody(rawBody),
        rawBody,
      };
      const { body } = result;
      if (
        !response.ok ||
        !isRecord(body) ||
        typeof body.instanceId !== "string" ||
        !isConnection(body.connection)
      ) {
        throw new Error(responseError(result));
      }
      setSelectedConnection(body.connection);
    } catch (error) {
      setDetailError(
        error instanceof Error
          ? error.message
          : String(error),
      );
    } finally {
      setDetailLoading(false);
    }
  }

  const lastUpdated = data ? formatDate(data.observedAt) : "No disponible";

  return (
    <section className="mx-auto w-full max-w-[1600px] space-y-6 p-4 sm:p-6 lg:p-8">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <div className="flex items-center gap-2 text-sm font-medium text-indigo-600 dark:text-[#00a884]">
            <Radio aria-hidden="true" className="size-4" />
            Administración
          </div>
          <h1 className="mt-2 text-2xl font-semibold tracking-tight text-slate-950 dark:text-white sm:text-3xl">
            Conexiones Realtime
          </h1>
          <p className="mt-2 max-w-3xl text-sm text-slate-600 dark:text-[#aebac1]">
            Conexiones WebSocket activas registradas en el proceso Rust consultado.
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <ConnectionIndicator
            detail="Comprobación independiente mediante /api/status → Nginx → Quarkus."
            icon={Server}
            label="Backend"
            state={backendConnection}
          />
          <ConnectionIndicator
            detail={
              gatewayError ||
              `Consulta administrativa a través de Quarkus → Rust. Instancia ${gateway?.instanceId ?? "no disponible"}.`
            }
            icon={Radio}
            label="Rust"
            state={gatewayConnection}
          />
          {gatewayError && (
            <button
              aria-label="Copiar respuesta de Rust"
              className="inline-flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-sm font-medium text-rose-700 transition hover:bg-rose-100 dark:border-rose-900/70 dark:bg-rose-950/30 dark:text-rose-200 dark:hover:bg-rose-950/50"
              onClick={() => void copyGatewayError()}
              type="button"
            >
              {copyFeedback?.error === gatewayError && !copyFeedback.message ? (
                <Check aria-hidden="true" className="size-4" />
              ) : (
                <Copy aria-hidden="true" className="size-4" />
              )}
              {copyFeedback?.error === gatewayError && !copyFeedback.message
                ? "Copiado"
                : "Copiar error"}
            </button>
          )}
          <button
            className="inline-flex items-center gap-2 rounded-xl border border-slate-200 bg-white px-3.5 py-2.5 text-sm font-medium text-slate-700 transition hover:bg-slate-50 disabled:opacity-60 dark:border-[#34434a] dark:bg-[#202c33] dark:text-[#e9edef] dark:hover:bg-[#26343b]"
            disabled={isRefreshing}
            onClick={() => setRefreshSignal((value) => value + 1)}
            type="button"
          >
            <RefreshCw aria-hidden="true" className={`size-4 ${isRefreshing ? "animate-spin" : ""}`} />
            Actualizar
          </button>
        </div>
      </div>

      {errorMessage && (
        <div
          className="flex items-start gap-3 rounded-2xl border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800 dark:border-rose-900/70 dark:bg-rose-950/30 dark:text-rose-200"
          role="alert"
        >
          <CircleAlert aria-hidden="true" className="mt-0.5 size-5 shrink-0" />
          <div>
            <p className="font-semibold">No se pudo actualizar la información</p>
            <pre className="mt-1 whitespace-pre-wrap break-all font-sans">{errorMessage}</pre>
            {copyFeedback?.error === gatewayError && copyFeedback.message && (
              <p className="mt-2">{copyFeedback.message}</p>
            )}
          </div>
        </div>
      )}

      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <SummaryCard
          detail="Sockets WebSocket actualmente registrados"
          icon={Activity}
          label="Conexiones activas"
          value={data?.summary.activeConnections ?? 0}
        />
        <SummaryCard
          detail="Cuentas distintas identificadas por user_id"
          icon={Users}
          label="Usuarios únicos"
          value={data?.summary.uniqueUsers ?? 0}
        />
        <SummaryCard
          detail="Dispositivos distintos entre las conexiones"
          icon={Smartphone}
          label="Dispositivos"
          value={data?.summary.connectedDevices ?? 0}
        />
        <SummaryCard
          detail="Sesiones de autenticación distintas identificadas"
          icon={Server}
          label="Sesiones"
          value={data?.summary.activeSessions ?? 0}
        />
      </div>

      <section className="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2">
            <span
              className={`size-2.5 rounded-full ${
                gateway?.status === "ready"
                  ? "bg-emerald-500"
                  : "bg-slate-400"
              }`}
            />
            <span className="text-sm font-semibold text-slate-900 dark:text-white">
              Gateway Rust: {gateway?.status === "ready" ? "Disponible" : "No disponible"}
            </span>
            {gateway && (
              <span className="text-xs text-slate-500 dark:text-[#8696a0]">
                Instancia {gateway.instanceId}
              </span>
            )}
          </div>
          <p className="inline-flex items-center gap-1.5 text-xs text-slate-500 dark:text-[#8696a0]">
            <Clock3 aria-hidden="true" className="size-3.5" />
            Actualizado: {lastUpdated}
          </p>
        </div>
      </section>

      <section className="overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-sm dark:border-[#26343b] dark:bg-[#111b21]">
        <div className="border-b border-slate-200 p-4 dark:border-[#26343b] sm:p-5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 className="text-lg font-semibold text-slate-950 dark:text-white">
                Conexiones activas
              </h2>
              <p className="mt-1 text-sm text-slate-500 dark:text-[#8696a0]">
                {visibleConnections.length} de {data?.connections.length ?? 0} conexiones
              </p>
            </div>
            {isRefreshing && (
              <span className="inline-flex items-center gap-2 text-xs text-slate-500 dark:text-[#8696a0]">
                <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
                Sincronizando
              </span>
            )}
          </div>

          <div className="mt-4 grid gap-3 sm:grid-cols-2 xl:grid-cols-5">
            <label className="relative sm:col-span-2 xl:col-span-1">
              <Search
                aria-hidden="true"
                className="pointer-events-none absolute left-3 top-1/2 size-4 -translate-y-1/2 text-slate-400"
              />
              <input
                className="w-full rounded-xl border border-slate-200 bg-white py-2.5 pl-9 pr-3 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 dark:border-[#34434a] dark:bg-[#202c33] dark:text-white"
                onChange={(event) => setSearch(event.target.value)}
                placeholder="Buscar usuario o identidad"
                value={search}
              />
            </label>
            <select
              aria-label="Filtrar por plataforma"
              className="rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm text-slate-900 outline-none focus:border-indigo-400 dark:border-[#34434a] dark:bg-[#202c33] dark:text-white"
              onChange={(event) => setPlatform(event.target.value)}
              value={platform}
            >
              <option value="all">Todas las plataformas</option>
              {platforms.map((value) => (
                <option key={value} value={value}>
                  {value === "UNKNOWN" ? "Desconocida" : platformLabel(value)}
                </option>
              ))}
            </select>
            <input
              aria-label="Filtrar por dispositivo"
              className="rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 dark:border-[#34434a] dark:bg-[#202c33] dark:text-white"
              onChange={(event) => setDeviceFilter(event.target.value)}
              placeholder="ID o nombre de dispositivo"
              value={deviceFilter}
            />
            <input
              aria-label="Filtrar por sesión"
              className="rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm text-slate-900 outline-none placeholder:text-slate-400 focus:border-indigo-400 dark:border-[#34434a] dark:bg-[#202c33] dark:text-white"
              onChange={(event) => setSessionFilter(event.target.value)}
              placeholder="ID de sesión"
              value={sessionFilter}
            />
            <select
              aria-label="Ordenar por fecha de conexión"
              className="rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm text-slate-900 outline-none focus:border-indigo-400 dark:border-[#34434a] dark:bg-[#202c33] dark:text-white"
              onChange={(event) => setSortOrder(event.target.value as "newest" | "oldest")}
              value={sortOrder}
            >
              <option value="newest">Más recientes primero</option>
              <option value="oldest">Más antiguas primero</option>
            </select>
          </div>
        </div>

        {isLoading ? (
          <div className="flex min-h-52 items-center justify-center gap-3 text-sm text-slate-500 dark:text-[#aebac1]">
            <LoaderCircle aria-hidden="true" className="size-5 animate-spin" />
            Cargando conexiones...
          </div>
        ) : !data ? (
          <div className="flex min-h-56 flex-col items-center justify-center px-5 text-center">
            <span className="rounded-2xl bg-amber-50 p-3 text-amber-700 dark:bg-amber-950/40 dark:text-amber-300">
              <CircleAlert aria-hidden="true" className="size-6" />
            </span>
            <h3 className="mt-4 font-semibold text-slate-900 dark:text-white">
              Información no disponible
            </h3>
            <p className="mt-1 max-w-md text-sm text-slate-500 dark:text-[#8696a0]">
              No se pudo obtener una instantánea del gateway. Se volverá a intentar automáticamente.
            </p>
          </div>
        ) : data.connections.length === 0 ? (
          <div className="flex min-h-56 flex-col items-center justify-center px-5 text-center">
            <span className="rounded-2xl bg-slate-100 p-3 text-slate-500 dark:bg-[#202c33] dark:text-[#aebac1]">
              <Radio aria-hidden="true" className="size-6" />
            </span>
            <h3 className="mt-4 font-semibold text-slate-900 dark:text-white">
              No hay conexiones activas
            </h3>
            <p className="mt-1 max-w-md text-sm text-slate-500 dark:text-[#8696a0]">
              El gateway Rust no tiene conexiones WebSocket registradas en este momento.
            </p>
          </div>
        ) : visibleConnections.length === 0 ? (
          <div className="px-5 py-12 text-center text-sm text-slate-500 dark:text-[#aebac1]">
            No hay conexiones que coincidan con los filtros.
          </div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full min-w-[1450px] border-collapse text-left text-sm">
              <thead className="bg-slate-50 text-xs uppercase tracking-wide text-slate-500 dark:bg-[#202c33] dark:text-[#aebac1]">
                <tr>
                  <th className="px-4 py-3 font-semibold">Usuario</th>
                  <th className="px-4 py-3 font-semibold">User ID</th>
                  <th className="px-4 py-3 font-semibold">Identity ID</th>
                  <th className="px-4 py-3 font-semibold">Identity Ref</th>
                  <th className="px-4 py-3 font-semibold">Device ID</th>
                  <th className="px-4 py-3 font-semibold">Session ID</th>
                  <th className="px-4 py-3 font-semibold">JTI</th>
                  <th className="px-4 py-3 font-semibold">Plataforma</th>
                  <th className="px-4 py-3 font-semibold">Conectado desde</th>
                  <th className="px-4 py-3 font-semibold">Última actividad</th>
                  <th className="px-4 py-3 font-semibold">Estado</th>
                  <th className="px-4 py-3 font-semibold">Detalle</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100 dark:divide-[#26343b]">
                {visibleConnections.map((connection) => (
                  <tr className="text-slate-700 dark:text-[#d1d7db]" key={connection.connectionId}>
                    <td className="px-4 py-3 font-medium text-slate-950 dark:text-white">
                      {display(connection.username)}
                    </td>
                    <td className="max-w-32 truncate px-4 py-3 font-mono text-xs" title={display(connection.userId)}>
                      {display(connection.userId)}
                    </td>
                    <td className="max-w-40 truncate px-4 py-3 font-mono text-xs" title={connection.identityId}>
                      {connection.identityId}
                    </td>
                    <td className="max-w-48 truncate px-4 py-3 font-mono text-xs" title={display(connection.identityRef)}>
                      {display(connection.identityRef)}
                    </td>
                    <td className="max-w-40 truncate px-4 py-3 font-mono text-xs" title={connection.deviceId}>
                      {connection.deviceId}
                      {connection.deviceName && (
                        <span className="mt-1 block font-sans text-xs text-slate-500 dark:text-[#8696a0]">
                          {connection.deviceName}
                        </span>
                      )}
                    </td>
                    <td className="max-w-40 truncate px-4 py-3 font-mono text-xs" title={display(connection.sessionId)}>
                      {display(connection.sessionId)}
                    </td>
                    <td className="max-w-40 truncate px-4 py-3 font-mono text-xs" title={display(connection.jti)}>
                      {display(connection.jti)}
                    </td>
                    <td className="px-4 py-3">{platformLabel(connection.platform)}</td>
                    <td className="whitespace-nowrap px-4 py-3 text-xs">
                      {formatDate(connection.connectedAt)}
                    </td>
                    <td className="whitespace-nowrap px-4 py-3 text-xs">
                      {formatDate(connection.lastActivityAt)}
                    </td>
                    <td className="px-4 py-3">
                      <span className="inline-flex items-center gap-1.5 rounded-full bg-emerald-50 px-2.5 py-1 text-xs font-medium text-emerald-700 dark:bg-emerald-950/50 dark:text-emerald-300">
                        <span className="size-1.5 rounded-full bg-emerald-500" />
                        Conectado
                      </span>
                    </td>
                    <td className="px-4 py-3">
                      <button
                        className="rounded-lg px-2.5 py-1.5 text-xs font-semibold text-indigo-700 hover:bg-indigo-50 dark:text-[#00a884] dark:hover:bg-[#202c33]"
                        onClick={() => void showDetails(connection.connectionId)}
                        type="button"
                      >
                        Consultar
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <p className="text-xs leading-5 text-slate-500 dark:text-[#8696a0]">
        La IP no se muestra porque Rust no la registra actualmente y no se confía en encabezados
        reenviados por clientes. El conteo y el inventario corresponden únicamente a la instancia
        consultada. Los tokens ya emitidos antes de actualizar Quarkus pueden carecer temporalmente
        de usuario, identidad global, sesión o plataforma hasta que se reconecten.
      </p>

      {(detailLoading || detailError || selectedConnection) && (
        <div
          className="fixed inset-0 z-[70] flex items-center justify-center bg-black/55 p-4"
          onClick={() => {
            if (!detailLoading) {
              setSelectedConnection(null);
              setDetailError("");
            }
          }}
          role="presentation"
        >
          <section
            aria-labelledby="realtime-detail-title"
            aria-modal="true"
            className="max-h-[90vh] w-full max-w-2xl overflow-y-auto rounded-2xl border border-slate-200 bg-white p-5 shadow-2xl dark:border-[#34434a] dark:bg-[#111b21] sm:p-6"
            onClick={(event) => event.stopPropagation()}
            role="dialog"
          >
            <div className="flex items-start justify-between gap-4">
              <div>
                <h2 className="text-lg font-semibold text-slate-950 dark:text-white" id="realtime-detail-title">
                  Detalle de conexión
                </h2>
                <p className="mt-1 text-sm text-slate-500 dark:text-[#8696a0]">
                  Datos entregados por el gateway Rust.
                </p>
              </div>
              <button
                aria-label="Cerrar detalle"
                className="rounded-lg p-2 text-slate-500 hover:bg-slate-100 dark:hover:bg-[#202c33]"
                onClick={() => {
                  setSelectedConnection(null);
                  setDetailError("");
                }}
                type="button"
              >
                <X aria-hidden="true" className="size-5" />
              </button>
            </div>
            {detailLoading ? (
              <div className="flex items-center justify-center gap-3 py-12 text-sm text-slate-500 dark:text-[#aebac1]">
                <LoaderCircle aria-hidden="true" className="size-5 animate-spin" />
                Consultando conexión...
              </div>
            ) : detailError ? (
              <div className="mt-5 rounded-xl border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800 dark:border-rose-900/70 dark:bg-rose-950/30 dark:text-rose-200" role="alert">
                {detailError}
              </div>
            ) : selectedConnection ? (
              <dl className="mt-4 grid gap-x-6 sm:grid-cols-2">
                <DetailField label="Connection ID" value={selectedConnection.connectionId} />
                <DetailField label="Estado" value="Conectado" />
                <DetailField label="Usuario" value={display(selectedConnection.username)} />
                <DetailField label="User ID" value={display(selectedConnection.userId)} />
                <DetailField label="Identity ID" value={selectedConnection.identityId} />
                <DetailField label="Identity Ref" value={display(selectedConnection.identityRef)} />
                <DetailField label="Device ID" value={selectedConnection.deviceId} />
                <DetailField label="Dispositivo" value={display(selectedConnection.deviceName)} />
                <DetailField label="Session ID" value={display(selectedConnection.sessionId)} />
                <DetailField label="JTI" value={display(selectedConnection.jti)} />
                <DetailField label="Plataforma" value={platformLabel(selectedConnection.platform)} />
                <DetailField label="Conectado desde" value={formatDate(selectedConnection.connectedAt)} />
                <DetailField label="Última actividad" value={formatDate(selectedConnection.lastActivityAt)} />
              </dl>
            ) : null}
          </section>
        </div>
      )}
    </section>
  );
}
